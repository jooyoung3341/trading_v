package com.trading.view.autotrade.engine;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import org.junit.jupiter.api.Test;

import com.trading.view.autotrade.engine.RuleStrategy.Dir;

class BacktestEngineTest {

	static final long H = 3_600_000L;

	/** 시가=종가=고가=저가 인 단순 봉 (open 지정 가능) */
	static Bars bars(double[] open, double[] high, double[] low, double[] close) {
		long[] t = new long[close.length];
		for (int i = 0; i < t.length; i++) t[i] = i * H;
		return new Bars(t, open, high, low, close, new double[close.length]);
	}

	static Bars flat(double... closes) {
		return bars(closes.clone(), closes.clone(), closes.clone(), closes.clone());
	}

	static Map<String, Object> cond(Object left, String op, Object right) {
		return Map.of("left", left, "op", op, "right", right);
	}

	static Map<String, Object> price() { return Map.of("ind", "PRICE"); }

	static Map<String, Object> value(Object v) { return Map.of("value", v); }

	/** 항상 롱 진입, 신호 청산 없음 */
	static Map<String, Object> alwaysLong(Map<String, Object> stop, Map<String, Object> tp) {
		return Map.of("entryLong", Map.of("all", List.of(cond(price(), "GT", value(0)))),
				"exit", Map.of("mode", "NONE"), "stopLoss", stop, "takeProfit", tp,
				"sizing", Map.of("type", "EQUITY_PERCENT", "pct", 100));
	}

	static BacktestEngine.Config cfg(int lev, double fee, boolean funding) {
		return new BacktestEngine.Config(10_000, lev, fee, 0, funding, H);
	}

	@Test
	void entersAtNextOpenAndClosesAtEnd() {
		// 신호(봉1 종가) → 봉2 시가 100 에 진입, 마지막 종가 120 에 종료 (END)
		Bars b = flat(100, 100, 100, 110, 120);
		var r = BacktestEngine.run(b, 1, new RuleStrategy(alwaysLong(Map.of("type", "NONE"), Map.of("type", "NONE")), Map.of()),
				cfg(1, 0, false), new TreeMap<>(), null);
		assertThat(r.trades()).hasSize(1);
		var t = r.trades().get(0);
		assertThat(t.entryPrice()).isEqualTo(100);
		assertThat(t.exitReason()).isEqualTo("END");
		assertThat(t.netPnl()).isCloseTo(10_000 * 0.2, within(1e-6)); // 수량 100, +20
		assertThat((double) r.metrics().get("totalReturnPct")).isCloseTo(20, within(1e-9));
	}

	@Test
	void feesAreChargedOnEntryAndExit() {
		Bars b = flat(100, 100, 100, 100);
		var r = BacktestEngine.run(b, 1, new RuleStrategy(alwaysLong(Map.of("type", "NONE"), Map.of("type", "NONE")), Map.of()),
				cfg(1, 0.001, false), new TreeMap<>(), null);
		// 진입 100 × 100개 × 0.1% + 청산 동일 = 20
		assertThat(r.trades().get(0).netPnl()).isCloseTo(-20, within(1e-6));
	}

	@Test
	void stopLossHitsAndGapFillsAtOpen() {
		// 손절 5% (95). 봉3: 시가 90 으로 갭 하락 → 손절가가 아닌 시가 90 에 체결
		double[] o = { 100, 100, 100, 90 }, h = { 100, 100, 100, 91 }, l = { 100, 100, 100, 89 }, c = { 100, 100, 100, 90 };
		var r = BacktestEngine.run(bars(o, h, l, c), 1, new RuleStrategy(alwaysLong(Map.of("type", "PERCENT", "pct", 5),
				Map.of("type", "NONE")), Map.of()), cfg(1, 0, false), new TreeMap<>(), null);
		var t = r.trades().get(0);
		assertThat(t.exitReason()).isEqualTo("SL");
		assertThat(t.exitPrice()).isEqualTo(90);
	}

	@Test
	void stopLossHasPriorityOverTakeProfitInSameBar() {
		// 같은 봉에서 손절(95)과 익절(110) 모두 닿음 → 보수적으로 손절
		double[] o = { 100, 100, 100, 100 }, h = { 100, 100, 100, 112 }, l = { 100, 100, 100, 94 }, c = { 100, 100, 100, 100 };
		var r = BacktestEngine.run(bars(o, h, l, c), 1, new RuleStrategy(alwaysLong(Map.of("type", "PERCENT", "pct", 5),
				Map.of("type", "PERCENT", "pct", 10)), Map.of()), cfg(1, 0, false), new TreeMap<>(), null);
		assertThat(r.trades().get(0).exitReason()).isEqualTo("SL");
		assertThat(r.trades().get(0).exitPrice()).isEqualTo(95);
	}

	@Test
	void takeProfitWithRMultiple() {
		// 손절 2% (98), 익절 2R → 104
		double[] o = { 100, 100, 100, 100 }, h = { 100, 100, 100, 105 }, l = { 100, 100, 100, 99 }, c = { 100, 100, 100, 104 };
		var r = BacktestEngine.run(bars(o, h, l, c), 1, new RuleStrategy(alwaysLong(Map.of("type", "PERCENT", "pct", 2),
				Map.of("type", "R_MULTIPLE", "r", 2)), Map.of()), cfg(1, 0, false), new TreeMap<>(), null);
		assertThat(r.trades().get(0).exitReason()).isEqualTo("TP");
		assertThat(r.trades().get(0).exitPrice()).isCloseTo(104, within(1e-9));
	}

	@Test
	void liquidationLosesMarginWithLeverage() {
		// 레버리지 10배, 손절 없음. 청산가 = 100 × (1 − 0.1 + 0.005) = 90.5. 저가 89 → 청산, 증거금 10,000 전액 손실
		double[] o = { 100, 100, 100, 95 }, h = { 100, 100, 100, 95 }, l = { 100, 100, 100, 89 }, c = { 100, 100, 100, 90 };
		var r = BacktestEngine.run(bars(o, h, l, c), 1, new RuleStrategy(alwaysLong(Map.of("type", "NONE"),
				Map.of("type", "NONE")), Map.of()), cfg(10, 0, false), new TreeMap<>(), null);
		var t = r.trades().get(0);
		assertThat(t.exitReason()).isEqualTo("LIQUIDATION");
		assertThat(t.netPnl()).isCloseTo(-10_000, within(1e-6));
		assertThat(r.metrics().get("liquidations")).isEqualTo(1);
	}

	@Test
	void fundingIsPaidByLongs() {
		// 봉3 구간에 펀딩 +0.1% → 롱(수량 100, 종가 100) 이 10 지불
		Bars b = flat(100, 100, 100, 100, 100);
		TreeMap<Long, Double> funding = new TreeMap<>(Map.of(3 * H + 1, 0.001));
		var r = BacktestEngine.run(b, 1, new RuleStrategy(alwaysLong(Map.of("type", "NONE"), Map.of("type", "NONE")), Map.of()),
				cfg(1, 0, true), funding, null);
		assertThat(r.trades().get(0).funding()).isCloseTo(-10, within(1e-9));
		assertThat(r.trades().get(0).netPnl()).isCloseTo(-10, within(1e-9));
	}

	@Test
	void crossAboveFiresOnlyOnCrossingBar() {
		Bars b = flat(10, 9, 8, 9, 11, 12, 13);
		Map<String, Object> def = Map.of("entryLong", Map.of("all",
				List.of(cond(price(), "CROSS_ABOVE", value("$level")))));
		RuleStrategy s = new RuleStrategy(def, Map.of("level", 10.0)).prepare(b);
		boolean[] fired = new boolean[b.size];
		for (int i = 0; i < b.size; i++) fired[i] = s.entry(Dir.LONG, i);
		assertThat(fired).containsExactly(false, false, false, false, true, false, false);
	}

	@Test
	void offsetDetectsDirectionChange() {
		// 가격이 내려가다(10→8) 오르기 시작(9) → "가격 > 1봉 전 가격" 이 처음 성립하는 봉 = 반등 시작
		Bars b = flat(10, 9, 8, 9, 10, 9);
		Map<String, Object> prev = Map.of("ind", "PRICE", "offset", 1);
		Map<String, Object> def = Map.of("entryLong", Map.of("all", List.of(cond(price(), "CROSS_ABOVE", prev))));
		RuleStrategy s = new RuleStrategy(def, Map.of()).prepare(b);
		boolean[] fired = new boolean[b.size];
		for (int i = 0; i < b.size; i++) fired[i] = s.entry(Dir.LONG, i);
		assertThat(fired).containsExactly(false, false, false, true, false, false);
	}

	@Test
	void indicatorsMatchReference() {
		double[] c = { 1, 2, 3, 4, 5, 6, 7, 8, 9, 10 };
		assertThat(Ta.sma(c, 3)[9]).isCloseTo(9, within(1e-12));
		assertThat(Ta.ema(c, 3)[2]).isCloseTo(2, within(1e-12));          // 시작값 = SMA
		assertThat(Ta.ema(c, 3)[3]).isCloseTo(4 * 0.5 + 2 * 0.5, within(1e-12));
		assertThat(Ta.wma(c, 3)[9]).isCloseTo((10 * 3 + 9 * 2 + 8) / 6.0, within(1e-12));
		assertThat(Ta.rsi(c, 3)[9]).isEqualTo(100);                       // 계속 상승
		assertThat(Ta.highestPrev(c, 3)[9]).isEqualTo(9);                   // 현재 봉 제외
	}

	@Test
	void validationRejectsBadDefinitions() {
		assertThatThrownBy(() -> new RuleStrategy(Map.of("exit", Map.of("mode", "NONE")), Map.of()).validate())
				.hasMessageContaining("진입 조건");
		Map<String, Object> bad = Map.of("entryLong", Map.of("all", List.of(cond(Map.of("ind", "EMA", "args", List.of("$nope")), "GT", value(1)))));
		assertThatThrownBy(() -> new RuleStrategy(bad, Map.of()).validate()).hasMessageContaining("$nope");
	}
}

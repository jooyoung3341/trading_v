package com.trading.view.autotrade.engine;

import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.TreeMap;
import java.util.function.IntConsumer;

import com.trading.view.autotrade.engine.RuleStrategy.Dir;

/**
 * 선물 백테스트 시뮬레이터 (포지션 1개, 롱/숏 전환 가능).
 *
 * 체결 규칙
 * - 신호는 봉 i 종가로 판단 → 다음 봉(i+1) 시가에 시장가 체결 (+슬리피지)
 * - 손절/익절/청산은 봉 안의 고가·저가로 판정. 같은 봉에서 손절과 익절이 모두 닿으면 보수적으로 손절 우선
 *   시가가 이미 손절가를 넘어 시작(갭)하면 시가에 체결
 * - 수수료: 진입·청산 모두 taker 수수료 (손절/익절도 시장가 주문으로 간주)
 * - 펀딩비: 펀딩 시각(보유 중)마다 명목가 × 펀딩비 (양수면 롱이 지불, 숏이 수취)
 * - 청산: 격리 마진 기준 근사 — 롱 청산가 = 진입가 × (1 − 1/레버리지 + 유지증거금률)
 *   청산되면 해당 포지션 증거금 전액 손실
 */
public final class BacktestEngine {

	public static final double MAINT_MARGIN_RATE = 0.005;

	public record Config(double initialCapital, int leverage, double takerFee, double slippageBps,
			boolean includeFunding, long barMs) {
	}

	public record Trade(int seq, Dir dir, long entryTime, double entryPrice, long exitTime, double exitPrice,
			double qty, double fee, double funding, double netPnl, double returnPct, String exitReason,
			double maePct, double mfePct) {
	}

	public record EquityPoint(long time, double equity, double drawdownPct, double benchmark, double price) {
	}

	public record Result(List<Trade> trades, List<EquityPoint> equity, Map<String, Object> metrics,
			Map<String, Double> monthlyReturns) {
	}

	private BacktestEngine() {
	}

	/**
	 * @param start   거래를 시작할 봉 인덱스 (그 이전은 지표 워밍업 용도)
	 * @param funding 펀딩 시각(ms) → 펀딩비 (includeFunding=false 면 무시)
	 */
	public static Result run(Bars b, int start, RuleStrategy s, Config cfg, NavigableMap<Long, Double> funding,
			IntConsumer progress) {
		s.prepare(b);
		double slip = cfg.slippageBps() / 10_000.0;
		double cash = cfg.initialCapital();       // 실현 손익 반영 잔고
		List<Trade> trades = new ArrayList<>();
		List<EquityPoint> curve = new ArrayList<>();

		Pos pos = null;
		Dir pendingEntry = null;   // 다음 봉 시가에 진입할 방향
		boolean pendingExit = false;
		int pendingSignalBar = -1;
		double peak = cash;
		double benchBase = b.close[Math.max(start, 0)];

		for (int i = Math.max(start, 1); i < b.size; i++) {
			double o = b.open[i], h = b.high[i], l = b.low[i], c = b.close[i];

			// 1) 이전 봉 신호 체결 (시가)
			if (pendingExit && pos != null) {
				double px = pos.dir == Dir.LONG ? o * (1 - slip) : o * (1 + slip);
				cash += close(pos, px, b.time[i], "SIGNAL", cfg, trades);
				pos = null;
			}
			if (pendingEntry != null && pos == null) {
				double px = pendingEntry == Dir.LONG ? o * (1 + slip) : o * (1 - slip);
				double sl = s.stopPrice(pendingEntry, pendingSignalBar, px);
				double tp = s.takeProfitPrice(pendingEntry, px, sl);
				double qty = s.quantity(cash, px, sl, cfg.leverage());
				if (qty > 0 && cash > 0) {
					pos = new Pos(pendingEntry, px, qty, b.time[i], sl, tp, cfg.leverage());
					pos.fee += px * qty * cfg.takerFee();
				}
			}
			pendingEntry = null;
			pendingExit = false;

			// 2) 봉 안에서 청산/손절/익절 판정
			if (pos != null) {
				pos.track(h, l);
				Double exitPx = null;
				String reason = null;
				boolean longPos = pos.dir == Dir.LONG;
				boolean slHit = !Double.isNaN(pos.sl) && (longPos ? l <= pos.sl : h >= pos.sl);
				boolean liqHit = longPos ? l <= pos.liq : h >= pos.liq;
				boolean slBeforeLiq = !Double.isNaN(pos.sl) && (longPos ? pos.sl > pos.liq : pos.sl < pos.liq);
				if (slHit && (slBeforeLiq || !liqHit)) {
					exitPx = longPos ? Math.min(o, pos.sl) * (1 - slip) : Math.max(o, pos.sl) * (1 + slip);
					reason = "SL";
				} else if (liqHit) {
					exitPx = pos.liq;
					reason = "LIQUIDATION";
				} else if (!Double.isNaN(pos.tp) && (longPos ? h >= pos.tp : l <= pos.tp)) {
					exitPx = longPos ? Math.max(o, pos.tp) : Math.min(o, pos.tp);
					reason = "TP";
				}
				if (exitPx != null) {
					cash += close(pos, exitPx, b.time[i], reason, cfg, trades);
					pos = null;
				}
			}

			// 3) 펀딩비 (이 봉 구간에 펀딩 시각이 있고 포지션 보유 중이면)
			if (pos != null && cfg.includeFunding() && funding != null) {
				for (Map.Entry<Long, Double> f : funding.subMap(b.time[i], true, b.time[i] + cfg.barMs(), false).entrySet()) {
					double paid = pos.qty * c * f.getValue() * (pos.dir == Dir.LONG ? 1 : -1);
					pos.funding -= paid;
				}
			}

			// 4) 종가 기준 평가손익 → 자산 곡선
			double equity = cash + (pos == null ? 0 : pos.unrealized(c) + pos.funding - pos.fee);
			peak = Math.max(peak, equity);
			curve.add(new EquityPoint(b.time[i], equity, peak > 0 ? (equity - peak) / peak * 100 : 0,
					cfg.initialCapital() * c / benchBase, c));

			// 5) 종가 기준 신호 판단 → 다음 봉에서 체결
			if (i < b.size - 1) {
				if (pos == null) {
					if (s.entry(Dir.LONG, i)) pendingEntry = Dir.LONG;
					else if (s.entry(Dir.SHORT, i)) pendingEntry = Dir.SHORT;
				} else if (s.exit(pos.dir, i)) {
					pendingExit = true;
					Dir opposite = pos.dir == Dir.LONG ? Dir.SHORT : Dir.LONG;
					if (s.entry(opposite, i)) pendingEntry = opposite; // 반대 신호면 바로 전환
				}
				pendingSignalBar = i;
			}
			if (cash <= 0 && pos == null) break; // 파산
			if (progress != null && (i & 511) == 0) progress.accept((int) ((i - start) * 100L / Math.max(1, b.size - start)));
		}
		if (pos != null) {
			cash += close(pos, b.close[b.size - 1], b.time[b.size - 1], "END", cfg, trades);
			EquityPoint last = curve.get(curve.size() - 1);
			curve.set(curve.size() - 1, new EquityPoint(last.time(), cash, last.drawdownPct(), last.benchmark(), last.price()));
		}
		return new Result(trades, curve, metrics(trades, curve, cfg), monthly(curve, cfg.initialCapital()));
	}

	/** 포지션 종료 → 실현 손익(수수료·펀딩 포함)을 반환하고 거래 기록 */
	private static double close(Pos p, double px, long time, String reason, BacktestEngine.Config cfg, List<Trade> trades) {
		double gross;
		double fee = p.fee + px * p.qty * cfg.takerFee();
		if ("LIQUIDATION".equals(reason)) {
			gross = -p.margin(); // 격리 증거금 전액 손실
		} else {
			gross = (p.dir == Dir.LONG ? px - p.entry : p.entry - px) * p.qty;
		}
		double net = gross - fee + p.funding;
		double mae = (p.dir == Dir.LONG ? (p.minLow - p.entry) : (p.entry - p.maxHigh)) / p.entry * 100;
		double mfe = (p.dir == Dir.LONG ? (p.maxHigh - p.entry) : (p.entry - p.minLow)) / p.entry * 100;
		trades.add(new Trade(trades.size() + 1, p.dir, p.entryTime, p.entry, time, px, p.qty, fee, p.funding, net,
				net / p.margin() * 100, reason, mae, mfe));
		return net;
	}

	// ------------------------------------------------------------------ 성과 지표

	static Map<String, Object> metrics(List<Trade> trades, List<EquityPoint> curve, Config cfg) {
		Map<String, Object> m = new LinkedHashMap<>();
		double init = cfg.initialCapital();
		double fin = curve.isEmpty() ? init : curve.get(curve.size() - 1).equity();
		m.put("initialCapital", init);
		m.put("finalEquity", fin);
		m.put("totalReturnPct", (fin - init) / init * 100);

		double years = curve.size() < 2 ? 0 : (curve.get(curve.size() - 1).time() - curve.get(0).time()) / (365.25 * 86_400_000.0);
		m.put("cagrPct", years > 0 && fin > 0 ? (Math.pow(fin / init, 1 / years) - 1) * 100 : null);
		m.put("maxDrawdownPct", curve.stream().mapToDouble(EquityPoint::drawdownPct).min().orElse(0));

		// 봉 단위 수익률로 샤프/소르티노 (무위험수익률 0, 연환산)
		double barsPerYear = 365.25 * 86_400_000.0 / cfg.barMs();
		double[] r = new double[Math.max(0, curve.size() - 1)];
		for (int i = 1; i < curve.size(); i++) {
			double prev = curve.get(i - 1).equity();
			r[i - 1] = prev > 0 ? curve.get(i).equity() / prev - 1 : 0;
		}
		double mean = 0, var = 0, down = 0;
		for (double x : r) mean += x;
		mean = r.length > 0 ? mean / r.length : 0;
		for (double x : r) { var += (x - mean) * (x - mean); if (x < 0) down += x * x; }
		double sd = r.length > 1 ? Math.sqrt(var / (r.length - 1)) : 0;
		double dsd = r.length > 1 ? Math.sqrt(down / (r.length - 1)) : 0;
		m.put("sharpe", sd > 0 ? mean / sd * Math.sqrt(barsPerYear) : null);
		m.put("sortino", dsd > 0 ? mean / dsd * Math.sqrt(barsPerYear) : null);

		int wins = 0, losses = 0, maxLossStreak = 0, streak = 0, liq = 0;
		double grossWin = 0, grossLoss = 0, fees = 0, funding = 0, holdMs = 0;
		for (Trade t : trades) {
			if (t.netPnl() > 0) { wins++; grossWin += t.netPnl(); streak = 0; }
			else { losses++; grossLoss += -t.netPnl(); streak++; maxLossStreak = Math.max(maxLossStreak, streak); }
			fees += t.fee();
			funding += t.funding();
			holdMs += t.exitTime() - t.entryTime();
			if ("LIQUIDATION".equals(t.exitReason())) liq++;
		}
		int n = trades.size();
		m.put("tradeCount", n);
		m.put("winRatePct", n > 0 ? wins * 100.0 / n : null);
		// 손실 거래가 없으면 PF 는 무한대 → null (표시: "∞"). 거래 자체가 없으면 0
		Double profitFactor = grossLoss > 0 ? Double.valueOf(grossWin / grossLoss) : (grossWin > 0 ? null : Double.valueOf(0));
		m.put("profitFactor", profitFactor);
		m.put("avgWin", wins > 0 ? grossWin / wins : null);
		m.put("avgLoss", losses > 0 ? -grossLoss / losses : null);
		m.put("avgWinLossRatio", wins > 0 && losses > 0 ? (grossWin / wins) / (grossLoss / losses) : null);
		m.put("expectancy", n > 0 ? (grossWin - grossLoss) / n : null);
		m.put("avgHoldingHours", n > 0 ? holdMs / n / 3_600_000.0 : null);
		m.put("totalFees", -fees);
		m.put("totalFunding", funding);
		m.put("liquidations", liq);
		m.put("maxConsecutiveLosses", maxLossStreak);
		m.put("longTrades", trades.stream().filter(t -> t.dir() == Dir.LONG).count());
		m.put("shortTrades", trades.stream().filter(t -> t.dir() == Dir.SHORT).count());
		double bench = curve.isEmpty() ? init : curve.get(curve.size() - 1).benchmark();
		m.put("buyHoldReturnPct", (bench - init) / init * 100);
		return m;
	}

	/** 월별 수익률(%) — 월말 자산 / 전월말 자산 */
	static Map<String, Double> monthly(List<EquityPoint> curve, double init) {
		DateTimeFormatter f = DateTimeFormatter.ofPattern("yyyy-MM").withZone(ZoneOffset.UTC);
		Map<String, Double> lastByMonth = new TreeMap<>();
		for (EquityPoint p : curve) lastByMonth.put(f.format(Instant.ofEpochMilli(p.time())), p.equity());
		Map<String, Double> out = new LinkedHashMap<>();
		double prev = init;
		for (Map.Entry<String, Double> e : lastByMonth.entrySet()) {
			out.put(e.getKey(), prev > 0 ? (e.getValue() / prev - 1) * 100 : 0);
			prev = e.getValue();
		}
		return out;
	}

	/** 열린 포지션 */
	private static final class Pos {
		final Dir dir;
		final double entry, qty, sl, tp, liq;
		final long entryTime;
		final int leverage;
		double fee, funding;
		double maxHigh, minLow;

		Pos(Dir dir, double entry, double qty, long entryTime, double sl, double tp, int leverage) {
			this.dir = dir;
			this.entry = entry;
			this.qty = qty;
			this.entryTime = entryTime;
			this.sl = sl;
			this.tp = tp;
			this.leverage = leverage;
			this.liq = dir == Dir.LONG ? entry * (1 - 1.0 / leverage + MAINT_MARGIN_RATE)
					: entry * (1 + 1.0 / leverage - MAINT_MARGIN_RATE);
			this.maxHigh = entry;
			this.minLow = entry;
		}

		double margin() { return entry * qty / leverage; }

		double unrealized(double px) { return (dir == Dir.LONG ? px - entry : entry - px) * qty; }

		void track(double h, double l) {
			maxHigh = Math.max(maxHigh, h);
			minLow = Math.min(minLow, l);
		}
	}

	/** 자산 곡선을 최대 n 점으로 줄임 (차트·저장용) */
	public static List<EquityPoint> downsample(List<EquityPoint> curve, int n) {
		if (curve.size() <= n) return curve;
		List<EquityPoint> out = new ArrayList<>(n);
		double step = (curve.size() - 1) / (double) (n - 1);
		for (int k = 0; k < n; k++) out.add(curve.get((int) Math.round(k * step)));
		return out;
	}
}

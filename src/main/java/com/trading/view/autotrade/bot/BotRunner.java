package com.trading.view.autotrade.bot;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.trading.view.account.domain.ExchangeAccount;
import com.trading.view.autotrade.engine.BacktestEngine;
import com.trading.view.autotrade.engine.Bars;
import com.trading.view.autotrade.engine.RuleStrategy;
import com.trading.view.autotrade.engine.RuleStrategy.Dir;
import com.trading.view.common.type.OrderSide;
import com.trading.view.common.type.OrderSource;
import com.trading.view.common.type.OrderType;
import com.trading.view.common.type.PositionMode;
import com.trading.view.common.type.PositionSide;
import com.trading.view.exchange.dto.ExCandle;
import com.trading.view.trading.application.PlaceOrderCommand;

/**
 * 봇 1개의 실행기. 모든 처리는 전용 단일 스레드에서 순서대로 수행된다.
 *
 * - 확정 봉(kline closed)마다 전략 평가 → 진입/청산 (백테스트와 같은 RuleStrategy)
 * - PAPER: 가상 체결. 손절/익절/청산은 실시간 봉 고가·저가로 감시. 수수료 반영, 펀딩비는 미반영
 * - LIVE(테스트넷): 시장가 주문 + 거래소 손절/익절 주문. 청산 신호 시 미체결 취소 후 시장가 reduce-only
 */
final class BotRunner {

	private static final Logger log = LoggerFactory.getLogger(BotRunner.class);
	private static final int WINDOW = 1000;

	record Kline(long t, double o, double h, double l, double c, double v, boolean closed) {
	}

	private final BotService.Config cfg;
	private final BotRuntimeManager mgr;
	private final long barMs;
	private final double takerFee;
	private final ExecutorService exec;
	private final List<ExCandle> window = new ArrayList<>();
	private ExchangeAccount liveAccount;

	private double equity;              // PAPER: 가상 잔고 (실현 손익 반영)
	private Map<String, Object> pos;     // 보유 포지션 {dir, entry, qty, sl, tp, liq, entryTime, fee}
	private volatile boolean stopped;

	BotRunner(BotService.Config cfg, BotRuntimeManager mgr, long barMs, double takerFee) {
		this.cfg = cfg;
		this.mgr = mgr;
		this.barMs = barMs;
		this.takerFee = takerFee;
		this.exec = Executors.newSingleThreadExecutor(r -> {
			Thread t = new Thread(r, "bot-" + cfg.id());
			t.setDaemon(true);
			return t;
		});
		this.equity = cfg.paperEquity() != null ? cfg.paperEquity() : cfg.allocatedCapital();
		this.pos = cfg.position();
	}

	String stream() {
		return cfg.symbol().toLowerCase() + "@kline_" + cfg.interval();
	}

	long id() {
		return cfg.id();
	}

	/** 시작: 과거 봉 로드 (실패 시 예외 → 시작 실패) */
	void start() {
		List<ExCandle> hist = mgr.market().candles(com.trading.view.exchange.ExchangeType.BINANCE_FUTURES, cfg.symbol(),
				cfg.interval(), null, null, WINDOW);
		long now = System.currentTimeMillis();
		for (ExCandle c : hist) if (c.openTime() + barMs <= now) window.add(c); // 진행 중인 봉 제외
		if ("LIVE".equals(cfg.mode())) {
			liveAccount = mgr.accounts().get(cfg.accountId());
			var client = mgr.clients().get(liveAccount.getExchange());
			var cred = mgr.accounts().credentialOf(liveAccount);
			client.changeMarginType(cred, cfg.symbol(), cfg.marginType());
			client.changeLeverage(cred, cfg.symbol(), cfg.leverage());
		}
		mgr.bots().log(cfg.id(), "INFO", String.format("시작: %s %s %s, 과거 봉 %d개 로드, 잔고 %.2f USDT%s",
				cfg.mode(), cfg.symbol(), cfg.interval(), window.size(), equity, pos != null ? ", 보유 포지션 이어받음" : ""));
	}

	void submit(Kline k) {
		if (!stopped) exec.submit(() -> safely(() -> handle(k)));
	}

	void shutdown() {
		stopped = true;
		exec.shutdown();
		try {
			exec.awaitTermination(5, TimeUnit.SECONDS);
		}
		catch (InterruptedException e) {
			Thread.currentThread().interrupt();
		}
	}

	/** 수동 정지 시 포지션 시장가 종료 */
	void closeNow(String reason) {
		Runnable task = () -> {
			if (pos == null) return;
			double px = window.isEmpty() ? (double) pos.get("entry") : window.get(window.size() - 1).close().doubleValue();
			exit(px, System.currentTimeMillis(), reason, "봇 정지 시 청산");
		};
		try {
			exec.submit(() -> safely(task)).get(30, TimeUnit.SECONDS);
		}
		catch (Exception e) {
			throw new IllegalStateException("포지션 종료 실패: " + e.getMessage(), e);
		}
	}

	// ================================================================== 처리

	private void handle(Kline k) {
		// 1) PAPER: 실시간 손절/익절/청산 감시
		if (pos != null && "PAPER".equals(cfg.mode())) checkStops(k);

		if (!k.closed()) return;
		ExCandle bar = new ExCandle(k.t(), bd(k.o()), bd(k.h()), bd(k.l()), bd(k.c()), bd(k.v()), BigDecimal.ZERO, 0, BigDecimal.ZERO);
		if (!window.isEmpty() && window.get(window.size() - 1).openTime() >= k.t()) return; // 중복
		window.add(bar);
		if (window.size() > WINDOW) window.remove(0);
		evaluate();
	}

	private void evaluate() {
		Bars bars = Bars.of(window);
		int i = bars.size - 1;
		long t = bars.time[i];
		double close = bars.close[i];
		RuleStrategy s = new RuleStrategy(cfg.definition(), cfg.params()).prepare(bars);

		if ("LIVE".equals(cfg.mode()) && pos != null) syncLivePosition(close, t);

		// 일 손실 한도
		if (cfg.dailyLossLimit() != null && mgr.bots().todayPnl(cfg.id()) <= -cfg.dailyLossLimit()) {
			if (pos == null) {
				mgr.bots().log(cfg.id(), "WARN", "일 손실 한도 도달 → 봇 일시정지");
				mgr.pauseAsync(cfg.id(), "일 손실 한도 도달");
				return;
			}
		}

		if (pos == null) {
			Dir d = s.entry(Dir.LONG, i) ? Dir.LONG : s.entry(Dir.SHORT, i) ? Dir.SHORT : null;
			if (d != null) enter(s, d, i, close, t);
		} else {
			Dir cur = Dir.valueOf((String) pos.get("dir"));
			if (s.exit(cur, i)) {
				exit(close, t, "SIGNAL", "청산 신호");
				Dir opp = cur == Dir.LONG ? Dir.SHORT : Dir.LONG;
				if (s.entry(opp, i)) enter(s, opp, i, close, t);
			}
		}
		mgr.bots().touchEvaluated(cfg.id());
	}

	private void enter(RuleStrategy s, Dir d, int i, double price, long t) {
		double sl = s.stopPrice(d, i, price);
		double tp = s.takeProfitPrice(d, price, sl);
		double qty = s.quantity(equity, price, sl, cfg.leverage());
		String type = d == Dir.LONG ? "ENTER_LONG" : "ENTER_SHORT";
		if (qty <= 0 || equity <= 0) {
			mgr.bots().signal(cfg.id(), t, type, price, nn(sl), nn(tp), qty, "SKIPPED", "잔고 부족");
			return;
		}
		double entryPx = price;
		if ("LIVE".equals(cfg.mode())) {
			var res = mgr.orders().place(liveAccount, new PlaceOrderCommand(cfg.symbol(), d == Dir.LONG ? OrderSide.BUY : OrderSide.SELL,
					positionSide(d), OrderType.MARKET, null, null, BigDecimal.valueOf(qty), null, null, false, null,
					Double.isNaN(tp) ? null : BigDecimal.valueOf(tp), Double.isNaN(sl) ? null : BigDecimal.valueOf(sl),
					OrderSource.BOT, cfg.id()));
			var order = res.order();
			if (order.getStatus() == com.trading.view.common.type.OrderStatus.REJECTED) {
				mgr.bots().signal(cfg.id(), t, type, price, nn(sl), nn(tp), qty, "ERROR", order.getRejectReason());
				mgr.bots().log(cfg.id(), "ERROR", "진입 주문 거절: " + order.getRejectReason());
				return;
			}
			if (order.getAvgPrice() != null && order.getAvgPrice().signum() > 0) entryPx = order.getAvgPrice().doubleValue();
			qty = res.normalizedQuantity().doubleValue();
		}
		double fee = entryPx * qty * takerFee;
		Map<String, Object> p = new LinkedHashMap<>();
		p.put("dir", d.name());
		p.put("entry", entryPx);
		p.put("qty", qty);
		p.put("sl", nn(sl));
		p.put("tp", nn(tp));
		p.put("liq", d == Dir.LONG ? entryPx * (1 - 1.0 / cfg.leverage() + BacktestEngine.MAINT_MARGIN_RATE)
				: entryPx * (1 + 1.0 / cfg.leverage() - BacktestEngine.MAINT_MARGIN_RATE));
		p.put("entryTime", System.currentTimeMillis());
		p.put("fee", fee);
		pos = p;
		mgr.bots().saveState(cfg.id(), equity, pos);
		mgr.bots().signal(cfg.id(), t, type, entryPx, nn(sl), nn(tp), qty, "ORDER_PLACED", null);
		mgr.bots().log(cfg.id(), "INFO", String.format("%s 진입 %.6f @ %s%s%s", d == Dir.LONG ? "롱" : "숏", qty, fmt(entryPx),
				Double.isNaN(sl) ? "" : ", 손절 " + fmt(sl), Double.isNaN(tp) ? "" : ", 익절 " + fmt(tp)));
	}

	private void exit(double price, long t, String reason, String why) {
		if (pos == null) return;
		Dir d = Dir.valueOf((String) pos.get("dir"));
		double qty = num(pos.get("qty")), entry = num(pos.get("entry"));
		double exitPx = price;
		if ("LIVE".equals(cfg.mode())) {
			var client = mgr.clients().get(liveAccount.getExchange());
			var cred = mgr.accounts().credentialOf(liveAccount);
			client.cancelAllOrders(cred, cfg.symbol()); // 남은 손절/익절 주문 정리
			var live = mgr.positions().positions(liveAccount).stream().filter(x -> x.symbol().equals(cfg.symbol())).findFirst();
			if (live.isPresent()) {
				var res = mgr.orders().place(liveAccount, new PlaceOrderCommand(cfg.symbol(), d == Dir.LONG ? OrderSide.SELL : OrderSide.BUY,
						positionSide(d), OrderType.MARKET, null, null, live.get().quantity(), null, null, true, null, null, null,
						OrderSource.BOT, cfg.id()));
				if (res.order().getAvgPrice() != null && res.order().getAvgPrice().signum() > 0) exitPx = res.order().getAvgPrice().doubleValue();
			}
		}
		double fee = num(pos.get("fee")) + exitPx * qty * takerFee;
		double net;
		if ("LIQUIDATION".equals(reason)) {
			net = -entry * qty / cfg.leverage() - fee;
		} else {
			net = (d == Dir.LONG ? exitPx - entry : entry - exitPx) * qty - fee;
		}
		equity += net;
		mgr.bots().roundTrip(cfg.id(), cfg.accountId(), cfg.symbol(), d.name(), qty, entry,
				"LIQUIDATION".equals(reason) ? (d == Dir.LONG ? entry - entry / cfg.leverage() : entry + entry / cfg.leverage()) : exitPx,
				fee, cfg.leverage(), reason, (long) num(pos.get("entryTime")), System.currentTimeMillis());
		mgr.bots().signal(cfg.id(), t, d == Dir.LONG ? "EXIT_LONG" : "EXIT_SHORT", exitPx, null, null, qty, "ORDER_PLACED", why);
		mgr.bots().log(cfg.id(), net >= 0 ? "INFO" : "WARN", String.format("%s 청산 (%s) @ %s, 손익 %+.2f USDT, 잔고 %.2f",
				d == Dir.LONG ? "롱" : "숏", reasonKo(reason), fmt(exitPx), net, equity));
		pos = null;
		mgr.bots().saveState(cfg.id(), equity, null);
	}

	/** PAPER: 봉 고가·저가로 손절(우선)/청산/익절 판정 */
	private void checkStops(Kline k) {
		Dir d = Dir.valueOf((String) pos.get("dir"));
		boolean lng = d == Dir.LONG;
		Double sl = dbl(pos.get("sl")), tp = dbl(pos.get("tp"));
		double liq = num(pos.get("liq"));
		boolean slHit = sl != null && (lng ? k.l() <= sl : k.h() >= sl);
		boolean liqHit = lng ? k.l() <= liq : k.h() >= liq;
		boolean slBeforeLiq = sl != null && (lng ? sl > liq : sl < liq);
		if (slHit && (slBeforeLiq || !liqHit)) exit(sl, k.t(), "SL", "손절가 도달");
		else if (liqHit) exit(liq, k.t(), "LIQUIDATION", "청산가 도달");
		else if (tp != null && (lng ? k.h() >= tp : k.l() <= tp)) exit(tp, k.t(), "TP", "익절가 도달");
	}

	/** LIVE: 거래소에서 손절/익절로 이미 닫혔는지 확인 */
	private void syncLivePosition(double close, long t) {
		boolean open = mgr.positions().positions(liveAccount).stream().anyMatch(x -> x.symbol().equals(cfg.symbol()));
		if (open) return;
		Dir d = Dir.valueOf((String) pos.get("dir"));
		double entry = num(pos.get("entry"));
		boolean profit = d == Dir.LONG ? close >= entry : close <= entry;
		Double px = profit ? dbl(pos.get("tp")) : dbl(pos.get("sl"));
		String reason = profit ? "TP" : "SL";
		// 거래소 체결가를 알 수 없으므로 손절/익절가(없으면 종가)로 근사 기록
		double exitPx = px != null ? px : close;
		double qty = num(pos.get("qty"));
		double fee = num(pos.get("fee")) + exitPx * qty * takerFee;
		double net = (d == Dir.LONG ? exitPx - entry : entry - exitPx) * qty - fee;
		equity += net;
		mgr.bots().roundTrip(cfg.id(), cfg.accountId(), cfg.symbol(), d.name(), qty, entry, exitPx, fee, cfg.leverage(),
				reason, (long) num(pos.get("entryTime")), System.currentTimeMillis());
		mgr.bots().log(cfg.id(), "INFO", "거래소에서 포지션이 종료됨 (" + reasonKo(reason) + " 추정, 근사 기록)");
		pos = null;
		mgr.bots().saveState(cfg.id(), equity, null);
	}

	private PositionSide positionSide(Dir d) {
		return liveAccount != null && liveAccount.getPositionMode() == PositionMode.HEDGE
				? (d == Dir.LONG ? PositionSide.LONG : PositionSide.SHORT) : PositionSide.BOTH;
	}

	/** 오류 처리: 3회 연속이면 ERROR 상태로 정지 */
	private void safely(Runnable r) {
		try {
			r.run();
		}
		catch (Exception e) {
			log.warn("봇 #{} 오류: {}", cfg.id(), e.getMessage());
			String msg = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
			mgr.bots().log(cfg.id(), "ERROR", msg);
			if (mgr.bots().recordError(cfg.id(), msg) >= 3) {
				mgr.bots().log(cfg.id(), "ERROR", "연속 오류 3회 → 봇 정지");
				mgr.failAsync(cfg.id(), "연속 오류: " + msg);
			}
		}
	}

	Map<String, Object> position() {
		return pos;
	}

	private static String reasonKo(String r) {
		return switch (r) {
			case "SL" -> "손절";
			case "TP" -> "익절";
			case "LIQUIDATION" -> "강제청산";
			case "SIGNAL" -> "신호";
			default -> "수동";
		};
	}

	private static Double nn(double v) {
		return Double.isNaN(v) ? null : v;
	}

	private static double num(Object o) {
		return o == null ? Double.NaN : ((Number) o).doubleValue();
	}

	private static Double dbl(Object o) {
		return o instanceof Number n ? n.doubleValue() : null;
	}

	private static BigDecimal bd(double v) {
		return BigDecimal.valueOf(v);
	}

	private static String fmt(double v) {
		return BigDecimal.valueOf(v).round(new java.math.MathContext(8)).stripTrailingZeros().toPlainString();
	}
}

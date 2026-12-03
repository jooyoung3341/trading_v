package com.trading.view.autotrade.bot;

import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArraySet;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Component;

import com.trading.view.account.application.ExchangeAccountService;
import com.trading.view.autotrade.backtest.BacktestService;
import com.trading.view.common.error.BusinessException;
import com.trading.view.common.error.ErrorCode;
import com.trading.view.exchange.ExchangeClientRegistry;
import com.trading.view.exchange.ExchangeType;
import com.trading.view.exchange.binance.BinanceMarketStreamClient;
import com.trading.view.market.application.MarketService;
import com.trading.view.trading.application.OrderService;
import com.trading.view.trading.application.PositionService;

import jakarta.annotation.PreDestroy;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 실행 중인 봇 관리: 시작/일시정지/정지, 서버 재시작 시 RUNNING 봇 자동 재개,
 * Binance kline 스트림 메시지를 해당 심볼·인터벌 봇들에게 전달.
 */
@Component
public class BotRuntimeManager {

	private static final Logger log = LoggerFactory.getLogger(BotRuntimeManager.class);

	private final BotService bots;
	private final MarketService market;
	private final ExchangeAccountService accounts;
	private final ExchangeClientRegistry clients;
	private final OrderService orders;
	private final PositionService positions;
	private final BinanceMarketStreamClient stream;
	private final JsonMapper jsonMapper;

	private final Map<Long, BotRunner> runners = new ConcurrentHashMap<>();
	private final Map<String, Set<BotRunner>> byStream = new ConcurrentHashMap<>();

	public BotRuntimeManager(BotService bots, MarketService market, ExchangeAccountService accounts,
			ExchangeClientRegistry clients, OrderService orders, PositionService positions,
			BinanceMarketStreamClient stream, JsonMapper jsonMapper) {
		this.bots = bots;
		this.market = market;
		this.accounts = accounts;
		this.clients = clients;
		this.orders = orders;
		this.positions = positions;
		this.stream = stream;
		this.jsonMapper = jsonMapper;
		stream.addListener(this::onStreamMessage);
	}

	@EventListener(ApplicationReadyEvent.class)
	public void resumeRunning() {
		for (Long id : bots.idsWithStatus("RUNNING")) {
			try {
				startRunner(id);
				bots.log(id, "INFO", "서버 재시작 후 자동 재개");
			}
			catch (Exception e) {
				bots.setStatus(id, "ERROR", "재개 실패: " + e.getMessage());
				log.warn("봇 #{} 재개 실패: {}", id, e.getMessage());
			}
		}
	}

	@PreDestroy
	void shutdown() {
		runners.values().forEach(BotRunner::shutdown);
	}

	// ================================================================== 제어

	public synchronized void start(long id) {
		if (runners.containsKey(id)) return;
		try {
			bots.setStatus(id, "RUNNING", null); // LIVE 는 계정·심볼당 1개 (유니크 인덱스)
		}
		catch (DuplicateKeyException e) {
			throw new BusinessException(ErrorCode.BOT_SYMBOL_CONFLICT);
		}
		try {
			startRunner(id);
		}
		catch (RuntimeException e) {
			bots.setStatus(id, "ERROR", "시작 실패: " + e.getMessage());
			bots.log(id, "ERROR", "시작 실패: " + e.getMessage());
			throw e;
		}
	}

	public synchronized void pause(long id, String message) {
		stopRunner(id);
		bots.setStatus(id, "PAUSED", message);
		bots.log(id, "INFO", "일시정지" + (message != null ? ": " + message : "") + " (보유 포지션 유지, 감시 중단)");
	}

	public synchronized void stop(long id, boolean closePosition) {
		BotRunner r = runners.get(id);
		if (closePosition && r != null) r.closeNow("MANUAL");
		stopRunner(id);
		bots.setStatus(id, "STOPPED", null);
		bots.log(id, "INFO", "정지" + (closePosition ? " (포지션 청산)" : ""));
	}

	/** 봇 스레드 안에서 호출되는 일시정지/정지 (데드락 방지를 위해 별도 스레드) */
	void pauseAsync(long id, String message) {
		new Thread(() -> pause(id, message), "bot-ctl-" + id).start();
	}

	void failAsync(long id, String message) {
		new Thread(() -> {
			synchronized (this) {
				stopRunner(id);
				bots.setStatus(id, "ERROR", message);
			}
		}, "bot-ctl-" + id).start();
	}

	public boolean isRunning(long id) {
		return runners.containsKey(id);
	}

	private void startRunner(long id) {
		BotService.Config cfg = bots.config(id);
		long barMs = BacktestService.BAR_MS.get(cfg.interval());
		double takerFee = market.getSymbol(ExchangeType.BINANCE_FUTURES, cfg.symbol()).getTakerFeeRate().doubleValue();
		BotRunner r = new BotRunner(cfg, this, barMs, takerFee);
		r.start();
		runners.put(id, r);
		byStream.computeIfAbsent(r.stream(), k -> new CopyOnWriteArraySet<>()).add(r);
		stream.acquire(r.stream());
	}

	private void stopRunner(long id) {
		BotRunner r = runners.remove(id);
		if (r == null) return;
		Set<BotRunner> set = byStream.get(r.stream());
		if (set != null) set.remove(r);
		stream.release(r.stream());
		r.shutdown();
	}

	// ================================================================== 스트림 → 봇

	private void onStreamMessage(String raw) {
		if (byStream.isEmpty() || !raw.contains("\"kline\"")) return;
		JsonNode data = jsonMapper.readTree(raw).get("data");
		if (data == null || !"kline".equals(data.path("e").asString())) return;
		JsonNode k = data.get("k");
		String key = k.path("s").asString().toLowerCase() + "@kline_" + k.path("i").asString();
		Set<BotRunner> set = byStream.get(key);
		if (set == null || set.isEmpty()) return;
		BotRunner.Kline kl = new BotRunner.Kline(k.path("t").asLong(), d(k, "o"), d(k, "h"), d(k, "l"), d(k, "c"), d(k, "v"),
				k.path("x").asBoolean());
		set.forEach(r -> r.submit(kl));
	}

	private static double d(JsonNode k, String f) {
		return Double.parseDouble(k.path(f).asString());
	}

	// ================================================================== BotRunner 가 쓰는 의존성

	BotService bots() { return bots; }
	MarketService market() { return market; }
	ExchangeAccountService accounts() { return accounts; }
	ExchangeClientRegistry clients() { return clients; }
	OrderService orders() { return orders; }
	PositionService positions() { return positions; }
}

package com.trading.view.market.stream;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.event.EventListener;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.messaging.SessionDisconnectEvent;
import org.springframework.web.socket.messaging.SessionSubscribeEvent;
import org.springframework.web.socket.messaging.SessionUnsubscribeEvent;

import com.trading.view.exchange.binance.BinanceMarketStreamClient;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 브라우저 STOMP 구독 ↔ Binance kline 스트림 중계.
 *
 * 브라우저가 /topic/market.{SYMBOL}.kline.{interval} 을 구독하면 Binance {symbol}@kline_{interval} 을 구독하고,
 * 수신한 kline 을 같은 토픽으로 브로드캐스트한다. 구독자가 모두 빠지면 Binance 구독도 해제한다.
 *
 * Payload: {"t":openTimeMs,"o":"..","h":"..","l":"..","c":"..","v":"..","x":closed}
 */
@Component
public class KlineStreamRelay {

	private static final Logger log = LoggerFactory.getLogger(KlineStreamRelay.class);

	/** /topic/market.BTCUSDT.kline.15m */
	private static final Pattern KLINE_TOPIC = Pattern
			.compile("^/topic/market\\.([A-Z0-9]{2,30})\\.kline\\.(1m|3m|5m|15m|30m|1h|2h|4h|6h|8h|12h|1d|3d|1w|1M)$");

	private final BinanceMarketStreamClient binance;
	private final SimpMessagingTemplate messaging;
	private final JsonMapper jsonMapper;

	/** sessionId → (subscriptionId → binance stream name) */
	private final Map<String, Map<String, String>> sessions = new ConcurrentHashMap<>();

	public KlineStreamRelay(BinanceMarketStreamClient binance, SimpMessagingTemplate messaging, JsonMapper jsonMapper) {
		this.binance = binance;
		this.messaging = messaging;
		this.jsonMapper = jsonMapper;
		binance.addListener(this::onBinanceMessage);
	}

	// ------------------------------------------------------------ STOMP 이벤트

	@EventListener
	public void onSubscribe(SessionSubscribeEvent event) {
		StompHeaderAccessor acc = StompHeaderAccessor.wrap(event.getMessage());
		String destination = acc.getDestination();
		if (destination == null || acc.getSessionId() == null || acc.getSubscriptionId() == null) {
			return;
		}
		Matcher m = KLINE_TOPIC.matcher(destination);
		if (!m.matches()) {
			return;
		}
		String stream = m.group(1).toLowerCase() + "@kline_" + m.group(2);
		sessions.computeIfAbsent(acc.getSessionId(), k -> new ConcurrentHashMap<>())
				.put(acc.getSubscriptionId(), stream);
		binance.acquire(stream);
	}

	@EventListener
	public void onUnsubscribe(SessionUnsubscribeEvent event) {
		StompHeaderAccessor acc = StompHeaderAccessor.wrap(event.getMessage());
		Map<String, String> subs = acc.getSessionId() != null ? sessions.get(acc.getSessionId()) : null;
		if (subs == null || acc.getSubscriptionId() == null) {
			return;
		}
		String stream = subs.remove(acc.getSubscriptionId());
		if (stream != null) {
			binance.release(stream);
		}
	}

	@EventListener
	public void onDisconnect(SessionDisconnectEvent event) {
		Map<String, String> subs = sessions.remove(event.getSessionId());
		if (subs != null) {
			subs.values().forEach(binance::release);
		}
	}

	// ------------------------------------------------------------ Binance 수신

	private void onBinanceMessage(String raw) {
		JsonNode root = jsonMapper.readTree(raw);
		JsonNode data = root.get("data");
		if (data == null || !"kline".equals(data.path("e").asString())) {
			if (root.has("error")) { // 다른 스트림(청산 등)은 각자의 리스너가 처리
				log.warn("Binance 스트림 오류 응답: {}", raw);
			}
			return; // 구독 응답({"result":null,"id":n}) 등
		}
		JsonNode k = data.get("k");
		String topic = "/topic/market." + k.path("s").asString() + ".kline." + k.path("i").asString();
		Map<String, Object> payload = new LinkedHashMap<>();
		payload.put("t", k.path("t").asLong());
		payload.put("o", k.path("o").asString());
		payload.put("h", k.path("h").asString());
		payload.put("l", k.path("l").asString());
		payload.put("c", k.path("c").asString());
		payload.put("v", k.path("v").asString());
		payload.put("x", k.path("x").asBoolean());
		messaging.convertAndSend(topic, (Object) payload);
	}
}

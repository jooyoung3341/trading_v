package com.trading.view.exchange.binance;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import jakarta.annotation.PreDestroy;

/**
 * Binance USDT-M 공개 시장 스트림 (WebSocket) 클라이언트.
 * 하나의 combined 연결(/stream)에 SUBSCRIBE/UNSUBSCRIBE 로 스트림을 동적으로 붙이고 뗀다.
 * 스트림별 참조 카운트로 마지막 구독자가 빠지면 해제한다.
 * 연결이 끊기면(Binance 는 24시간마다 강제 종료) 지수 백오프로 재연결 후 활성 스트림을 다시 구독한다.
 */
@Component
public class BinanceMarketStreamClient {

	private static final Logger log = LoggerFactory.getLogger(BinanceMarketStreamClient.class);
	private static final long MAX_BACKOFF_MS = 30_000;

	private final URI endpoint;
	private final HttpClient httpClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
	private final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
		Thread t = new Thread(r, "binance-market-ws");
		t.setDaemon(true);
		return t;
	});
	private final Map<String, Integer> refCounts = new ConcurrentHashMap<>();
	private final AtomicInteger requestId = new AtomicInteger();

	private final List<Consumer<String>> listeners = new java.util.concurrent.CopyOnWriteArrayList<>();
	private WebSocket ws;
	private boolean connecting;
	private long backoffMs = 1_000;
	private CompletableFuture<?> sendChain = CompletableFuture.completedFuture(null);
	private volatile boolean shuttingDown;

	/** 구독 중인데 이 시간 동안 메시지가 없으면 "조용히 죽은" 연결로 보고 재연결 */
	private static final long SILENCE_TIMEOUT_MS = 60_000;
	private volatile long lastMessageAt = System.currentTimeMillis();

	public BinanceMarketStreamClient(BinanceProperties props) {
		String path = props.marketStreamPath() != null ? props.marketStreamPath() : "/market/stream";
		this.endpoint = URI.create(props.wsBaseUrl() + path);
		scheduler.scheduleWithFixedDelay(this::checkSilence, 30, 30, TimeUnit.SECONDS);
	}

	private void checkSilence() {
		WebSocket socket;
		synchronized (this) {
			socket = ws;
			if (socket == null || refCounts.isEmpty()
					|| System.currentTimeMillis() - lastMessageAt < SILENCE_TIMEOUT_MS) {
				return;
			}
			log.warn("Binance 시장 스트림 {}초간 무응답 → 재연결", SILENCE_TIMEOUT_MS / 1000);
			ws = null;
		}
		socket.abort();
		scheduleReconnect();
	}

	/** combined 스트림 원문 메시지({"stream":..,"data":..}) 수신 리스너 등록 (여러 개 가능) */
	public void addListener(Consumer<String> listener) {
		listeners.add(listener);
	}

	public void removeListener(Consumer<String> listener) {
		listeners.remove(listener);
	}

	/** 스트림 구독 (예: "btcusdt@kline_15m"). 처음 구독자일 때만 Binance 에 SUBSCRIBE */
	public synchronized void acquire(String stream) {
		int count = refCounts.merge(stream, 1, Integer::sum);
		if (count == 1) {
			if (ws != null) {
				send("SUBSCRIBE", List.of(stream));
			}
			else {
				connect(); // 연결되면 refCounts 전체를 구독
			}
		}
	}

	/** 구독 해제. 마지막 구독자일 때만 Binance 에 UNSUBSCRIBE */
	public synchronized void release(String stream) {
		Integer count = refCounts.get(stream);
		if (count == null) {
			return;
		}
		if (count <= 1) {
			refCounts.remove(stream);
			if (ws != null) {
				send("UNSUBSCRIBE", List.of(stream));
			}
		}
		else {
			refCounts.put(stream, count - 1);
		}
	}

	public synchronized boolean isConnected() {
		return ws != null;
	}

	// ---------------------------------------------------------------------

	private synchronized void connect() {
		if (ws != null || connecting || shuttingDown) {
			return;
		}
		connecting = true;
		log.info("Binance 시장 스트림 연결: {}", endpoint);
		httpClient.newWebSocketBuilder()
				.connectTimeout(Duration.ofSeconds(5))
				.buildAsync(endpoint, new Listener())
				.whenComplete((socket, error) -> {
					synchronized (this) {
						connecting = false;
						if (error != null) {
							log.warn("Binance 시장 스트림 연결 실패: {}", error.getMessage());
							scheduleReconnect();
							return;
						}
						ws = socket;
						lastMessageAt = System.currentTimeMillis();
						backoffMs = 1_000;
						sendChain = CompletableFuture.completedFuture(null);
						if (!refCounts.isEmpty()) {
							send("SUBSCRIBE", List.copyOf(refCounts.keySet()));
						}
					}
				});
	}

	private synchronized void onDisconnected(WebSocket source, String reason) {
		if (source != ws) {
			return; // 이미 교체된(abort 된) 이전 소켓의 늦은 이벤트
		}
		ws = null;
		if (shuttingDown) {
			return;
		}
		log.warn("Binance 시장 스트림 끊김: {}", reason);
		scheduleReconnect();
	}

	private synchronized void scheduleReconnect() {
		if (refCounts.isEmpty() || shuttingDown) {
			return; // 구독자가 없으면 재연결하지 않음 (다음 acquire 때 연결)
		}
		long delay = backoffMs;
		backoffMs = Math.min(backoffMs * 2, MAX_BACKOFF_MS);
		scheduler.schedule(this::connect, delay, TimeUnit.MILLISECONDS);
	}

	/** JDK WebSocket 은 이전 send 완료 전 다음 send 를 허용하지 않으므로 체인으로 직렬화 */
	private synchronized void send(String method, List<String> streams) {
		WebSocket socket = ws;
		if (socket == null || streams.isEmpty()) {
			return;
		}
		String json = "{\"method\":\"" + method + "\",\"params\":[\""
				+ String.join("\",\"", streams) + "\"],\"id\":" + requestId.incrementAndGet() + "}";
		sendChain = sendChain
				.thenCompose(v -> socket.sendText(json, true))
				.exceptionally(e -> {
					log.warn("Binance 스트림 {} 전송 실패: {}", method, e.getMessage());
					return null;
				});
	}

	@PreDestroy
	public void shutdown() {
		shuttingDown = true;
		WebSocket socket;
		synchronized (this) {
			socket = ws;
			ws = null;
		}
		if (socket != null) {
			socket.abort();
		}
		scheduler.shutdownNow();
	}

	private final class Listener implements WebSocket.Listener {

		private final StringBuilder buffer = new StringBuilder();

		@Override
		public CompletionStage<?> onText(WebSocket webSocket, CharSequence data, boolean last) {
			buffer.append(data);
			lastMessageAt = System.currentTimeMillis();
			if (last) {
				String message = buffer.toString();
				buffer.setLength(0);
				for (Consumer<String> l : listeners) {
					try {
						l.accept(message);
					}
					catch (Exception e) {
						log.debug("스트림 메시지 처리 오류: {}", e.getMessage());
					}
				}
			}
			webSocket.request(1);
			return null;
		}

		@Override
		public CompletionStage<?> onClose(WebSocket webSocket, int statusCode, String reason) {
			onDisconnected(webSocket, "close " + statusCode + " " + reason);
			return null;
		}

		@Override
		public void onError(WebSocket webSocket, Throwable error) {
			onDisconnected(webSocket, "error " + error.getMessage());
		}
	}
}

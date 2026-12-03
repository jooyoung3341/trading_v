package com.trading.view.exchange.binance;

import java.math.BigDecimal;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpMethod;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.util.StreamUtils;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;

import com.trading.view.common.type.MarginType;
import com.trading.view.common.type.OrderSide;
import com.trading.view.common.type.OrderStatus;
import com.trading.view.common.type.OrderType;
import com.trading.view.common.type.PositionSide;
import com.trading.view.exchange.ExchangeClient;
import com.trading.view.exchange.ExchangeException;
import com.trading.view.exchange.ExchangeType;
import com.trading.view.exchange.dto.ApiCredential;
import com.trading.view.exchange.dto.ExBalance;
import com.trading.view.exchange.dto.ExCandle;
import com.trading.view.exchange.dto.ExOrder;
import com.trading.view.exchange.dto.ExPlaceOrderRequest;
import com.trading.view.exchange.dto.ExPosition;
import com.trading.view.exchange.dto.ExSymbol;
import com.trading.view.exchange.dto.ExTicker;

/**
 * Binance USDT-M Futures REST 어댑터.
 * 엔드포인트 버전/weight 는 거래소 공지로 변경될 수 있으므로 상수를 이 클래스에서만 관리한다.
 * TODO(Phase 1+): 레이트리밋(X-MBX-USED-WEIGHT-1M) 토큰버킷, User Data Stream, Market WS
 */
@Component
public class BinanceFuturesClient implements ExchangeClient {

	private static final Logger log = LoggerFactory.getLogger(BinanceFuturesClient.class);

	private static final String EXCHANGE_INFO = "/fapi/v1/exchangeInfo";
	private static final String KLINES = "/fapi/v1/klines";
	private static final String TICKER_24H = "/fapi/v1/ticker/24hr";
	private static final String SERVER_TIME = "/fapi/v1/time";
	private static final String ACCOUNT = "/fapi/v3/account";
	private static final String POSITION_RISK = "/fapi/v2/positionRisk";
	private static final String OPEN_ORDERS = "/fapi/v1/openOrders";
	private static final String ORDER = "/fapi/v1/order";
	private static final String ALL_OPEN_ORDERS = "/fapi/v1/allOpenOrders";
	private static final String LEVERAGE = "/fapi/v1/leverage";
	private static final String MARGIN_TYPE = "/fapi/v1/marginType";

	private static final int ERR_TIMESTAMP_OUTSIDE_RECV_WINDOW = -1021;
	private static final int ERR_NO_NEED_TO_CHANGE_MARGIN_TYPE = -4046;

	private static final Pattern ERR_CODE = Pattern.compile("\"code\"\\s*:\\s*(-?\\d+)");
	private static final Pattern ERR_MSG = Pattern.compile("\"msg\"\\s*:\\s*\"([^\"]*)\"");

	private static final ParameterizedTypeReference<Map<String, Object>> MAP = new ParameterizedTypeReference<>() {
	};
	private static final ParameterizedTypeReference<List<Map<String, Object>>> LIST_OF_MAP = new ParameterizedTypeReference<>() {
	};
	private static final ParameterizedTypeReference<List<List<Object>>> LIST_OF_LIST = new ParameterizedTypeReference<>() {
	};

	private final BinanceProperties props;
	private final RestClient mainnet;
	private final RestClient testnet;

	private volatile long mainnetTimeOffsetMs;
	private volatile long testnetTimeOffsetMs;

	public BinanceFuturesClient(BinanceProperties props) {
		this.props = props;
		HttpClient httpClient = HttpClient.newBuilder()
				.connectTimeout(Duration.ofMillis(props.connectTimeoutMs()))
				.build();
		JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(httpClient);
		factory.setReadTimeout(Duration.ofMillis(props.readTimeoutMs()));
		this.mainnet = RestClient.builder().baseUrl(props.restBaseUrl()).requestFactory(factory).build();
		this.testnet = RestClient.builder().baseUrl(props.testnetRestBaseUrl()).requestFactory(factory).build();
	}

	@Override
	public ExchangeType type() {
		return ExchangeType.BINANCE_FUTURES;
	}

	// =====================================================================
	// Market (public, 항상 MAINNET 시세 사용)
	// =====================================================================

	@Override
	public List<ExSymbol> fetchSymbols() {
		Map<String, Object> info = publicGet(EXCHANGE_INFO, Map.of(), MAP);
		List<ExSymbol> result = new ArrayList<>();
		for (Map<String, Object> s : listOfMap(info.get("symbols"))) {
			Map<String, Map<String, Object>> filters = new LinkedHashMap<>();
			for (Map<String, Object> f : listOfMap(s.get("filters"))) {
				filters.put(str(f.get("filterType")), f);
			}
			Map<String, Object> price = filters.getOrDefault("PRICE_FILTER", Map.of());
			Map<String, Object> lot = filters.getOrDefault("LOT_SIZE", Map.of());
			Map<String, Object> marketLot = filters.getOrDefault("MARKET_LOT_SIZE", lot);
			Map<String, Object> notional = filters.getOrDefault("MIN_NOTIONAL", Map.of());
			Map<String, Object> percent = filters.getOrDefault("PERCENT_PRICE", Map.of());
			result.add(new ExSymbol(
					str(s.get("symbol")), str(s.get("baseAsset")), str(s.get("quoteAsset")), str(s.get("marginAsset")),
					str(s.get("contractType")), epochOrNull(s.get("deliveryDate")), str(s.get("status")),
					bd(price.get("tickSize")), bd(lot.get("stepSize")), bd(lot.get("minQty")), bd(lot.get("maxQty")),
					bd(marketLot.get("stepSize")), bd(marketLot.get("maxQty")), bd(notional.get("notional")),
					intVal(s.get("pricePrecision")), intVal(s.get("quantityPrecision")),
					bd(percent.get("multiplierUp")), bd(percent.get("multiplierDown")),
					epochOrNull(s.get("onboardDate"))));
		}
		return result;
	}

	/** Binance 공개 데이터(미결제약정·롱숏비율 등 파생 지표) 원시 조회 — 배열 응답 */
	public List<Map<String, Object>> publicList(String path, Map<String, ?> params) {
		return publicGet(path, params, LIST_OF_MAP);
	}

	/** Binance 공개 데이터 원시 조회 — 객체 응답 */
	public Map<String, Object> publicObject(String path, Map<String, ?> params) {
		return publicGet(path, params, MAP);
	}

	@Override
	public List<ExTicker> fetchTickers24h() {
		List<Map<String, Object>> rows = publicGet(TICKER_24H, Map.of(), LIST_OF_MAP);
		return rows.stream().map(r -> new ExTicker(str(r.get("symbol")), bd(r.get("lastPrice")),
				bd(r.get("priceChangePercent")), bd(r.get("quoteVolume")), bd(r.get("highPrice")),
				bd(r.get("lowPrice")))).toList();
	}

	@Override
	public List<ExCandle> fetchCandles(String symbol, String interval, Instant from, Instant to, int limit) {
		Map<String, Object> params = new LinkedHashMap<>();
		params.put("symbol", symbol);
		params.put("interval", interval);
		params.put("startTime", from != null ? from.toEpochMilli() : null);
		params.put("endTime", to != null ? to.toEpochMilli() : null);
		params.put("limit", Math.min(Math.max(limit, 1), 1500));
		List<List<Object>> rows = publicGet(KLINES, params, LIST_OF_LIST);
		return rows.stream().map(r -> new ExCandle(
				((Number) r.get(0)).longValue(), bd(r.get(1)), bd(r.get(2)), bd(r.get(3)), bd(r.get(4)),
				bd(r.get(5)), bd(r.get(7)), ((Number) r.get(8)).intValue(), bd(r.get(9)))).toList();
	}

	// =====================================================================
	// Account (signed)
	// =====================================================================

	@Override
	public ExBalance fetchBalance(ApiCredential cred) {
		Map<String, Object> account = signed(cred, HttpMethod.GET, ACCOUNT, new LinkedHashMap<>(), MAP);
		for (Map<String, Object> a : listOfMap(account.get("assets"))) {
			if ("USDT".equals(a.get("asset"))) {
				return new ExBalance("USDT", bd(a.get("walletBalance")), bd(a.get("unrealizedProfit")),
						bd(a.get("marginBalance")), bd(a.get("availableBalance")), bd(a.get("initialMargin")),
						bd(a.get("maintMargin")));
			}
		}
		return new ExBalance("USDT", BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO,
				BigDecimal.ZERO, BigDecimal.ZERO);
	}

	@Override
	public List<ExPosition> fetchPositions(ApiCredential cred) {
		List<Map<String, Object>> rows = signed(cred, HttpMethod.GET, POSITION_RISK, new LinkedHashMap<>(),
				LIST_OF_MAP);
		return rows.stream()
				.filter(p -> bd(p.get("positionAmt")).signum() != 0)
				.map(p -> new ExPosition(
						str(p.get("symbol")), PositionSide.valueOf(str(p.get("positionSide"))),
						bd(p.get("positionAmt")), bd(p.get("entryPrice")), bdOrNull(p.get("breakEvenPrice")),
						bd(p.get("markPrice")), bdOrNull(p.get("liquidationPrice")), bd(p.get("unRealizedProfit")),
						bd(p.get("notional")), bdOrNull(p.get("initialMargin")), bdOrNull(p.get("isolatedMargin")),
						p.get("leverage") != null ? intVal(p.get("leverage")) : null,
						"isolated".equalsIgnoreCase(str(p.get("marginType"))) ? MarginType.ISOLATED : MarginType.CROSS,
						epochOrNull(p.get("updateTime"))))
				.toList();
	}

	@Override
	public List<ExOrder> fetchOpenOrders(ApiCredential cred, String symbol) {
		Map<String, Object> params = new LinkedHashMap<>();
		params.put("symbol", symbol);
		return signed(cred, HttpMethod.GET, OPEN_ORDERS, params, LIST_OF_MAP).stream().map(this::toOrder).toList();
	}

	// =====================================================================
	// Trading (signed)
	// =====================================================================

	@Override
	public ExOrder placeOrder(ApiCredential cred, ExPlaceOrderRequest req) {
		Map<String, Object> p = new LinkedHashMap<>();
		p.put("symbol", req.symbol());
		p.put("side", req.side().name());
		p.put("positionSide", req.positionSide().name());
		p.put("type", req.type().name());
		p.put("timeInForce", req.timeInForce() != null ? req.timeInForce().name() : null);
		p.put("quantity", req.closePosition() ? null : plain(req.quantity()));
		p.put("price", plain(req.price()));
		p.put("stopPrice", plain(req.stopPrice()));
		p.put("workingType", req.workingType() != null ? req.workingType().name() : null);
		// Hedge 모드(positionSide=LONG/SHORT)에서는 reduceOnly 파라미터를 보내면 거래소가 거절한다
		p.put("reduceOnly", req.reduceOnly() && req.positionSide() == PositionSide.BOTH ? "true" : null);
		p.put("closePosition", req.closePosition() ? "true" : null);
		p.put("callbackRate", plain(req.callbackRate()));
		p.put("newClientOrderId", req.clientOrderId());
		p.put("newOrderRespType", "RESULT");
		return toOrder(signed(cred, HttpMethod.POST, ORDER, p, MAP));
	}

	@Override
	public ExOrder queryOrder(ApiCredential cred, String symbol, String clientOrderId) {
		Map<String, Object> p = new LinkedHashMap<>();
		p.put("symbol", symbol);
		p.put("origClientOrderId", clientOrderId);
		return toOrder(signed(cred, HttpMethod.GET, ORDER, p, MAP));
	}

	@Override
	public ExOrder cancelOrder(ApiCredential cred, String symbol, String clientOrderId) {
		Map<String, Object> p = new LinkedHashMap<>();
		p.put("symbol", symbol);
		p.put("origClientOrderId", clientOrderId);
		return toOrder(signed(cred, HttpMethod.DELETE, ORDER, p, MAP));
	}

	@Override
	public void cancelAllOrders(ApiCredential cred, String symbol) {
		Map<String, Object> p = new LinkedHashMap<>();
		p.put("symbol", symbol);
		signed(cred, HttpMethod.DELETE, ALL_OPEN_ORDERS, p, MAP);
	}

	@Override
	public BigDecimal changeLeverage(ApiCredential cred, String symbol, int leverage) {
		Map<String, Object> p = new LinkedHashMap<>();
		p.put("symbol", symbol);
		p.put("leverage", leverage);
		Map<String, Object> res = signed(cred, HttpMethod.POST, LEVERAGE, p, MAP);
		return bdOrNull(res.get("maxNotionalValue"));
	}

	@Override
	public void changeMarginType(ApiCredential cred, String symbol, String marginType) {
		Map<String, Object> p = new LinkedHashMap<>();
		p.put("symbol", symbol);
		p.put("marginType", "CROSS".equals(marginType) ? "CROSSED" : "ISOLATED");
		try {
			signed(cred, HttpMethod.POST, MARGIN_TYPE, p, MAP);
		}
		catch (ExchangeException e) {
			if (!Integer.valueOf(ERR_NO_NEED_TO_CHANGE_MARGIN_TYPE).equals(e.getExchangeCode())) {
				throw e;
			}
		}
	}

	// =====================================================================
	// Server time sync
	// =====================================================================

	@Scheduled(initialDelay = 5_000, fixedDelay = 600_000)
	public void syncServerTime() {
		mainnetTimeOffsetMs = measureOffset(mainnet, mainnetTimeOffsetMs);
		testnetTimeOffsetMs = measureOffset(testnet, testnetTimeOffsetMs);
	}

	private long measureOffset(RestClient client, long previous) {
		try {
			long before = System.currentTimeMillis();
			Map<String, Object> res = client.get().uri(SERVER_TIME).retrieve().body(MAP);
			long after = System.currentTimeMillis();
			long serverTime = ((Number) res.get("serverTime")).longValue();
			return serverTime - (before + after) / 2;
		}
		catch (Exception e) {
			log.warn("Binance 서버 시간 동기화 실패: {}", e.getMessage());
			return previous;
		}
	}

	// =====================================================================
	// HTTP helpers
	// =====================================================================

	private <T> T publicGet(String path, Map<String, ?> params, ParameterizedTypeReference<T> type) {
		String query = BinanceSigner.toQuery(params);
		URI uri = URI.create(props.restBaseUrl() + path + (query.isEmpty() ? "" : "?" + query));
		return execute(() -> mainnet.get().uri(uri).retrieve()
				.onStatus(s -> s.isError(), (req, res) -> {
					throw toException(res.getStatusCode().value(),
							StreamUtils.copyToString(res.getBody(), StandardCharsets.UTF_8));
				})
				.body(type));
	}

	private <T> T signed(ApiCredential cred, HttpMethod method, String path, Map<String, Object> params,
			ParameterizedTypeReference<T> type) {
		try {
			return doSigned(cred, method, path, params, type);
		}
		catch (ExchangeException e) {
			// 시간 오차로 거절된 경우만 1회 재동기화 후 재시도 (거래소가 요청을 처리하지 않았음이 확실한 오류)
			if (Integer.valueOf(ERR_TIMESTAMP_OUTSIDE_RECV_WINDOW).equals(e.getExchangeCode())) {
				syncServerTime();
				return doSigned(cred, method, path, params, type);
			}
			throw e;
		}
	}

	private <T> T doSigned(ApiCredential cred, HttpMethod method, String path, Map<String, Object> params,
			ParameterizedTypeReference<T> type) {
		Map<String, Object> p = new LinkedHashMap<>(params);
		long offset = cred.testnet() ? testnetTimeOffsetMs : mainnetTimeOffsetMs;
		p.put("recvWindow", props.recvWindow());
		p.put("timestamp", System.currentTimeMillis() + offset);
		String query = BinanceSigner.toQuery(p);
		String signedQuery = query + "&signature=" + BinanceSigner.sign(query, cred.apiSecret());
		String base = cred.testnet() ? props.testnetRestBaseUrl() : props.restBaseUrl();
		RestClient client = cred.testnet() ? testnet : mainnet;
		URI uri = URI.create(base + path + "?" + signedQuery);
		return execute(() -> client.method(method).uri(uri)
				.header("X-MBX-APIKEY", cred.apiKey())
				.retrieve()
				.onStatus(s -> s.isError(), (req, res) -> {
					throw toException(res.getStatusCode().value(),
							StreamUtils.copyToString(res.getBody(), StandardCharsets.UTF_8));
				})
				.body(type));
	}

	private <T> T execute(java.util.function.Supplier<T> call) {
		try {
			return call.get();
		}
		catch (ExchangeException e) {
			throw e;
		}
		catch (ResourceAccessException e) {
			boolean timeout = hasCause(e, HttpTimeoutException.class) || hasCause(e, SocketTimeoutException.class);
			throw new ExchangeException(type(), 0, null, e.getMessage(), timeout, e);
		}
	}

	private ExchangeException toException(int status, String body) {
		Integer code = null;
		String msg = body;
		Matcher cm = ERR_CODE.matcher(body);
		if (cm.find()) {
			code = Integer.valueOf(cm.group(1));
		}
		Matcher mm = ERR_MSG.matcher(body);
		if (mm.find()) {
			msg = mm.group(1);
		}
		return new ExchangeException(type(), status, code, msg, false, null);
	}

	private static boolean hasCause(Throwable t, Class<? extends Throwable> type) {
		for (Throwable c = t; c != null; c = c.getCause()) {
			if (type.isInstance(c)) {
				return true;
			}
		}
		return false;
	}

	// =====================================================================
	// Mapping helpers
	// =====================================================================

	private ExOrder toOrder(Map<String, Object> o) {
		String status = str(o.get("status"));
		OrderStatus mapped = switch (status) {
			case "NEW" -> OrderStatus.NEW;
			case "PARTIALLY_FILLED" -> OrderStatus.PARTIALLY_FILLED;
			case "FILLED" -> OrderStatus.FILLED;
			case "CANCELED" -> OrderStatus.CANCELED;
			case "REJECTED" -> OrderStatus.REJECTED;
			case "EXPIRED", "EXPIRED_IN_MATCH" -> OrderStatus.EXPIRED;
			default -> OrderStatus.UNKNOWN;
		};
		String orderType = o.get("origType") != null ? str(o.get("origType")) : str(o.get("type"));
		return new ExOrder(str(o.get("symbol")), str(o.get("orderId")), str(o.get("clientOrderId")),
				OrderSide.valueOf(str(o.get("side"))), PositionSide.valueOf(str(o.get("positionSide"))),
				OrderType.valueOf(orderType), mapped, bdOrNull(o.get("price")), bdOrNull(o.get("stopPrice")),
				bdOrNull(o.get("origQty")), bd(o.get("executedQty")), bdOrNull(o.get("avgPrice")),
				bd(o.get("cumQuote")), Boolean.TRUE.equals(o.get("reduceOnly")),
				Boolean.TRUE.equals(o.get("closePosition")), epochOrNull(o.get("updateTime")));
	}

	@SuppressWarnings("unchecked")
	private static List<Map<String, Object>> listOfMap(Object o) {
		return o instanceof List<?> l ? (List<Map<String, Object>>) l : List.of();
	}

	private static String str(Object o) {
		return o == null ? null : String.valueOf(o);
	}

	private static int intVal(Object o) {
		return o instanceof Number n ? n.intValue() : Integer.parseInt(String.valueOf(o));
	}

	private static BigDecimal bd(Object o) {
		BigDecimal v = bdOrNull(o);
		return v != null ? v : BigDecimal.ZERO;
	}

	private static BigDecimal bdOrNull(Object o) {
		if (o == null || String.valueOf(o).isBlank()) {
			return null;
		}
		return new BigDecimal(String.valueOf(o));
	}

	private static Instant epochOrNull(Object o) {
		return o instanceof Number n && n.longValue() > 0 ? Instant.ofEpochMilli(n.longValue()) : null;
	}

	private static String plain(BigDecimal v) {
		return v == null ? null : v.stripTrailingZeros().toPlainString();
	}
}

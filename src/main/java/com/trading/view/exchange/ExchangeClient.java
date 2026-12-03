package com.trading.view.exchange;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

import com.trading.view.exchange.dto.ApiCredential;
import com.trading.view.exchange.dto.ExBalance;
import com.trading.view.exchange.dto.ExCandle;
import com.trading.view.exchange.dto.ExOrder;
import com.trading.view.exchange.dto.ExPlaceOrderRequest;
import com.trading.view.exchange.dto.ExPosition;
import com.trading.view.exchange.dto.ExSymbol;
import com.trading.view.exchange.dto.ExTicker;

/**
 * 거래소 중립 선물 API. 구현체는 거래소별 어댑터(binance/, bybit/ ...).
 * docs/design/01-system-architecture.md §4
 */
public interface ExchangeClient {

	ExchangeType type();

	// ---- Market (public) ----
	List<ExSymbol> fetchSymbols();

	/** 전 심볼 24시간 시세 (Binance weight 40 — 호출 측에서 캐시할 것) */
	List<ExTicker> fetchTickers24h();

	/** @param from/to null 허용. limit 최대 1500 */
	List<ExCandle> fetchCandles(String symbol, String interval, Instant from, Instant to, int limit);

	// ---- Account (signed) ----
	ExBalance fetchBalance(ApiCredential cred);

	List<ExPosition> fetchPositions(ApiCredential cred);

	List<ExOrder> fetchOpenOrders(ApiCredential cred, String symbol);

	// ---- Trading (signed) ----
	/** 자동 재시도 금지. 타임아웃 시 {@link #queryOrder} 로 확정 */
	ExOrder placeOrder(ApiCredential cred, ExPlaceOrderRequest req);

	ExOrder queryOrder(ApiCredential cred, String symbol, String clientOrderId);

	ExOrder cancelOrder(ApiCredential cred, String symbol, String clientOrderId);

	void cancelAllOrders(ApiCredential cred, String symbol);

	BigDecimal changeLeverage(ApiCredential cred, String symbol, int leverage);

	void changeMarginType(ApiCredential cred, String symbol, String marginType);
}

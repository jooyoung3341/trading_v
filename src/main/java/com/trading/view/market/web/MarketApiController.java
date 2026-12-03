package com.trading.view.market.web;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.trading.view.common.response.ApiResponse;
import com.trading.view.exchange.ExchangeType;
import com.trading.view.market.application.MarketService;

/** API-MKT-* (docs/design/05-api-spec.md §3.3) */
@RestController
@RequestMapping("/api/v1/market")
public class MarketApiController {

	private final MarketService marketService;

	public MarketApiController(MarketService marketService) {
		this.marketService = marketService;
	}

	/** API-MKT-001 (TODO: 24h 티커 요약 포함) */
	@GetMapping("/symbols")
	public ApiResponse<List<SymbolResponse>> symbols(
			@RequestParam(defaultValue = "BINANCE_FUTURES") ExchangeType exchange,
			@RequestParam(required = false) String q) {
		String query = q == null ? null : q.trim().toUpperCase();
		return ApiResponse.ok(marketService.tradableSymbols(exchange).stream()
				.filter(s -> query == null || query.isEmpty() || s.getSymbol().contains(query))
				.map(SymbolResponse::from)
				.toList());
	}

	/** 코인 목록 + 24h 시세 (차트 상단 심볼 선택기). 기본: USDT 마켓 무기한(PERPETUAL)만, 거래대금 내림차순 */
	@GetMapping("/tickers")
	public ApiResponse<List<MarketService.TickerView>> tickers(
			@RequestParam(defaultValue = "BINANCE_FUTURES") ExchangeType exchange,
			@RequestParam(defaultValue = "PERPETUAL") String contractType,
			@RequestParam(defaultValue = "USDT") String quoteAsset) {
		return ApiResponse.ok(marketService.tickers(exchange,
				"ALL".equalsIgnoreCase(contractType) ? null : contractType,
				"ALL".equalsIgnoreCase(quoteAsset) ? null : quoteAsset));
	}

	/** API-MKT-002 */
	@GetMapping("/symbols/{symbol}")
	public ApiResponse<SymbolResponse> symbol(@PathVariable String symbol,
			@RequestParam(defaultValue = "BINANCE_FUTURES") ExchangeType exchange) {
		return ApiResponse.ok(SymbolResponse.from(marketService.getSymbol(exchange, symbol)));
	}

	/** API-MKT-003. 응답 키는 차트용으로 단축 (t,o,h,l,c,v,qv) */
	@GetMapping("/candles")
	public ApiResponse<Map<String, Object>> candles(
			@RequestParam(defaultValue = "BINANCE_FUTURES") ExchangeType exchange,
			@RequestParam String symbol,
			@RequestParam String interval,
			@RequestParam(required = false) Long startTime,
			@RequestParam(required = false) Long endTime,
			@RequestParam(defaultValue = "500") int limit) {
		var candles = marketService.candles(exchange, symbol, interval,
				startTime != null ? Instant.ofEpochMilli(startTime) : null,
				endTime != null ? Instant.ofEpochMilli(endTime) : null, limit)
				.stream()
				.map(c -> Map.<String, Object>of("t", c.openTime(), "o", c.open().toPlainString(),
						"h", c.high().toPlainString(), "l", c.low().toPlainString(), "c", c.close().toPlainString(),
						"v", c.volume().toPlainString(), "qv", c.quoteVolume().toPlainString()))
				.toList();
		return ApiResponse.ok(Map.of("symbol", symbol.toUpperCase(), "interval", interval, "candles", candles));
	}
}

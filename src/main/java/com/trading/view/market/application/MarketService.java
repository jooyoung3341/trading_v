package com.trading.view.market.application;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.trading.view.common.error.BusinessException;
import com.trading.view.common.error.ErrorCode;
import com.trading.view.exchange.ExchangeClientRegistry;
import com.trading.view.exchange.ExchangeType;
import com.trading.view.exchange.dto.ExCandle;
import com.trading.view.exchange.dto.ExSymbol;
import com.trading.view.exchange.dto.ExTicker;
import com.trading.view.market.domain.FuturesSymbol;
import com.trading.view.market.repository.FuturesSymbolRepository;

/**
 * 심볼(계약 스펙) / 캔들 조회.
 * TODO(Phase 1): 캔들 DB 캐시(candle 테이블) + 누락 구간만 거래소 조회, Redis 티커 캐시
 */
@Service
public class MarketService {

	private static final Logger log = LoggerFactory.getLogger(MarketService.class);

	public static final Set<String> INTERVALS = Set.of("1m", "3m", "5m", "15m", "30m", "1h", "4h", "1d");

	private final FuturesSymbolRepository symbolRepository;
	private final ExchangeClientRegistry clients;

	public MarketService(FuturesSymbolRepository symbolRepository, ExchangeClientRegistry clients) {
		this.symbolRepository = symbolRepository;
		this.clients = clients;
	}

	@Transactional
	public int syncSymbols(ExchangeType exchange) {
		List<ExSymbol> remote = clients.get(exchange).fetchSymbols();
		Map<String, FuturesSymbol> existing = symbolRepository.findAll().stream()
				.filter(s -> s.getExchange() == exchange)
				.collect(Collectors.toMap(FuturesSymbol::getSymbol, Function.identity()));
		for (ExSymbol s : remote) {
			FuturesSymbol entity = existing.getOrDefault(s.symbol(), new FuturesSymbol(exchange, s.symbol()));
			entity.apply(s);
			symbolRepository.save(entity);
		}
		log.info("{} 심볼 동기화 완료: {}건", exchange, remote.size());
		return remote.size();
	}

	@Transactional(readOnly = true)
	public List<FuturesSymbol> tradableSymbols(ExchangeType exchange) {
		return symbolRepository.findByExchangeAndStatusOrderBySymbolAsc(exchange, "TRADING");
	}

	@Transactional(readOnly = true)
	public FuturesSymbol getSymbol(ExchangeType exchange, String symbol) {
		return symbolRepository.findById(new FuturesSymbol.Key(exchange, symbol.toUpperCase()))
				.orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND, "심볼을 찾을 수 없습니다: " + symbol));
	}

	/**
	 * 코인 목록 + 24시간 시세 (무기한·거래중 심볼만, 거래대금 내림차순).
	 * Binance 24hr 전체 조회는 weight 40 이므로 5초 캐시한다.
	 */
	public List<TickerView> tickers(ExchangeType exchange, String contractType, String quoteAsset) {
		Map<String, ExTicker> bySymbol = cachedTickers(exchange);
		return tradableSymbols(exchange).stream()
				.filter(s -> contractType == null || contractType.equalsIgnoreCase(s.getContractType()))
				.filter(s -> quoteAsset == null || quoteAsset.equalsIgnoreCase(s.getQuoteAsset()))
				.map(s -> {
					ExTicker t = bySymbol.get(s.getSymbol());
					return new TickerView(s.getSymbol(), s.getBaseAsset(), s.getQuoteAsset(), s.getPricePrecision(),
							t != null ? t.lastPrice() : null, t != null ? t.priceChangePercent() : null,
							t != null ? t.quoteVolume() : BigDecimal.ZERO,
							t != null ? t.highPrice() : null, t != null ? t.lowPrice() : null);
				})
				.sorted(Comparator.comparing(TickerView::quoteVolume).reversed())
				.toList();
	}

	private static final long TICKER_TTL_MS = 5_000;
	private volatile Map<String, ExTicker> tickerCache = Map.of();
	private volatile long tickerCachedAt;

	private synchronized Map<String, ExTicker> cachedTickers(ExchangeType exchange) {
		if (System.currentTimeMillis() - tickerCachedAt > TICKER_TTL_MS) {
			tickerCache = clients.get(exchange).fetchTickers24h().stream()
					.collect(Collectors.toMap(ExTicker::symbol, Function.identity(), (a, b) -> a));
			tickerCachedAt = System.currentTimeMillis();
		}
		return tickerCache;
	}

	public record TickerView(String symbol, String baseAsset, String quoteAsset, int pricePrecision,
			BigDecimal lastPrice, BigDecimal changePercent, BigDecimal quoteVolume, BigDecimal highPrice,
			BigDecimal lowPrice) {
	}

	public List<ExCandle> candles(ExchangeType exchange, String symbol, String interval, Instant from, Instant to,
			int limit) {
		if (!INTERVALS.contains(interval)) {
			throw new BusinessException(ErrorCode.VALIDATION_FAILED, "지원하지 않는 인터벌: " + interval);
		}
		return clients.get(exchange).fetchCandles(symbol.toUpperCase(), interval, from, to, limit);
	}
}

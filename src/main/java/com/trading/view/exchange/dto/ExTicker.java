package com.trading.view.exchange.dto;

import java.math.BigDecimal;

/** 24시간 롤링 시세 */
public record ExTicker(String symbol, BigDecimal lastPrice, BigDecimal priceChangePercent, BigDecimal quoteVolume,
		BigDecimal highPrice, BigDecimal lowPrice) {
}

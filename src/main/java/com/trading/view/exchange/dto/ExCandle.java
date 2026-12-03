package com.trading.view.exchange.dto;

import java.math.BigDecimal;

/** openTime 은 epoch ms */
public record ExCandle(long openTime, BigDecimal open, BigDecimal high, BigDecimal low, BigDecimal close,
		BigDecimal volume, BigDecimal quoteVolume, int tradeCount, BigDecimal takerBuyVolume) {
}

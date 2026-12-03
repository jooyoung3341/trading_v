package com.trading.view.exchange.dto;

import java.math.BigDecimal;
import java.time.Instant;

/** 거래소 중립 선물 계약 스펙 */
public record ExSymbol(
		String symbol,
		String baseAsset,
		String quoteAsset,
		String marginAsset,
		String contractType,
		Instant deliveryDate,
		String status,
		BigDecimal tickSize,
		BigDecimal stepSize,
		BigDecimal minQty,
		BigDecimal maxQty,
		BigDecimal marketStepSize,
		BigDecimal marketMaxQty,
		BigDecimal minNotional,
		int pricePrecision,
		int qtyPrecision,
		BigDecimal priceUpPct,
		BigDecimal priceDownPct,
		Instant onboardDate) {
}

package com.trading.view.market.web;

import java.math.BigDecimal;

import com.trading.view.market.domain.FuturesSymbol;

/** BigDecimal 은 JacksonConfig 에 의해 문자열로 직렬화된다 */
public record SymbolResponse(
		String symbol,
		String baseAsset,
		String quoteAsset,
		String contractType,
		String status,
		BigDecimal tickSize,
		BigDecimal stepSize,
		BigDecimal minQty,
		BigDecimal minNotional,
		int pricePrecision,
		int qtyPrecision,
		int maxLeverage,
		BigDecimal makerFeeRate,
		BigDecimal takerFeeRate) {

	public static SymbolResponse from(FuturesSymbol s) {
		return new SymbolResponse(s.getSymbol(), s.getBaseAsset(), s.getQuoteAsset(), s.getContractType(),
				s.getStatus(), s.getTickSize(), s.getStepSize(), s.getMinQty(), s.getMinNotional(),
				s.getPricePrecision(), s.getQtyPrecision(), s.getMaxLeverage(), s.getMakerFeeRate(),
				s.getTakerFeeRate());
	}
}

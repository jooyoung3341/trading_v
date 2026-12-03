package com.trading.view.exchange.dto;

import java.math.BigDecimal;
import java.time.Instant;

import com.trading.view.common.type.MarginType;
import com.trading.view.common.type.PositionSide;

/** positionAmt 는 부호 포함 (One-way 에서 음수 = 숏) */
public record ExPosition(
		String symbol,
		PositionSide positionSide,
		BigDecimal positionAmt,
		BigDecimal entryPrice,
		BigDecimal breakEvenPrice,
		BigDecimal markPrice,
		BigDecimal liquidationPrice,
		BigDecimal unrealizedPnl,
		BigDecimal notional,
		BigDecimal initialMargin,
		BigDecimal isolatedMargin,
		Integer leverage,
		MarginType marginType,
		Instant updateTime) {
}

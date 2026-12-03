package com.trading.view.exchange.dto;

import java.math.BigDecimal;
import java.time.Instant;

import com.trading.view.common.type.OrderSide;
import com.trading.view.common.type.OrderStatus;
import com.trading.view.common.type.OrderType;
import com.trading.view.common.type.PositionSide;

public record ExOrder(
		String symbol,
		String exchangeOrderId,
		String clientOrderId,
		OrderSide side,
		PositionSide positionSide,
		OrderType type,
		OrderStatus status,
		BigDecimal price,
		BigDecimal stopPrice,
		BigDecimal origQty,
		BigDecimal executedQty,
		BigDecimal avgPrice,
		BigDecimal cumQuote,
		boolean reduceOnly,
		boolean closePosition,
		Instant updateTime) {
}

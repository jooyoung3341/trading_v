package com.trading.view.trading.web;

import java.math.BigDecimal;
import java.time.Instant;

import com.trading.view.trading.domain.FuturesOrder;

public record OrderResponse(Long id, String clientOrderId, String exchangeOrderId, Long parentOrderId, String symbol,
		String side, String positionSide, String type, String timeInForce, BigDecimal price, BigDecimal stopPrice,
		BigDecimal quantity, BigDecimal executedQty, BigDecimal avgPrice, boolean reduceOnly, boolean closePosition,
		String status, String rejectReason, String source, Instant createdAt) {

	public static OrderResponse from(FuturesOrder o) {
		return new OrderResponse(o.getId(), o.getClientOrderId(), o.getExchangeOrderId(), o.getParentOrderId(),
				o.getSymbol(), o.getSide().name(), o.getPositionSide().name(), o.getOrderType().name(),
				o.getTimeInForce() != null ? o.getTimeInForce().name() : null, o.getPrice(), o.getStopPrice(),
				o.getQuantity(), o.getExecutedQty(), o.getAvgPrice(), o.isReduceOnly(), o.isClosePosition(),
				o.getStatus().name(), o.getRejectReason(), o.getSource().name(), o.getCreatedAt());
	}
}

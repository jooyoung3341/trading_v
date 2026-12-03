package com.trading.view.exchange.dto;

import java.math.BigDecimal;

import com.trading.view.common.type.OrderSide;
import com.trading.view.common.type.OrderType;
import com.trading.view.common.type.PositionSide;
import com.trading.view.common.type.TimeInForce;
import com.trading.view.common.type.WorkingType;

/**
 * 거래소 전송용 주문. 가격/수량은 호출 전에 tickSize/stepSize 로 정규화되어 있어야 한다.
 */
public record ExPlaceOrderRequest(
		String symbol,
		String clientOrderId,
		OrderSide side,
		PositionSide positionSide,
		OrderType type,
		TimeInForce timeInForce,
		BigDecimal price,
		BigDecimal stopPrice,
		WorkingType workingType,
		BigDecimal quantity,
		boolean reduceOnly,
		boolean closePosition,
		BigDecimal callbackRate) {
}

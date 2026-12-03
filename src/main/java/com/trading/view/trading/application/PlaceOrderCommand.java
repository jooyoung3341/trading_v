package com.trading.view.trading.application;

import java.math.BigDecimal;

import com.trading.view.common.type.OrderSide;
import com.trading.view.common.type.OrderSource;
import com.trading.view.common.type.OrderType;
import com.trading.view.common.type.PositionSide;
import com.trading.view.common.type.TimeInForce;
import com.trading.view.common.type.WorkingType;

/** 수동/봇 공통 주문 명령. quantity 는 기초자산(BASE) 단위 */
public record PlaceOrderCommand(
		String symbol,
		OrderSide side,
		PositionSide positionSide,
		OrderType type,
		BigDecimal price,
		BigDecimal stopPrice,
		BigDecimal quantity,
		TimeInForce timeInForce,
		WorkingType workingType,
		boolean reduceOnly,
		BigDecimal callbackRate,
		BigDecimal takeProfitPrice,
		BigDecimal stopLossPrice,
		OrderSource source,
		Long botId) {
}

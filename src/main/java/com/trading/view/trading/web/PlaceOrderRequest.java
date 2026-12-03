package com.trading.view.trading.web;

import java.math.BigDecimal;

import com.trading.view.common.type.OrderSide;
import com.trading.view.common.type.OrderSource;
import com.trading.view.common.type.OrderType;
import com.trading.view.common.type.PositionSide;
import com.trading.view.common.type.TimeInForce;
import com.trading.view.common.type.WorkingType;
import com.trading.view.trading.application.PlaceOrderCommand;

import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

/** API-ORD-001 (docs/design/05-api-spec.md §3.4) */
public record PlaceOrderRequest(
		Long accountId,
		@NotBlank String symbol,
		@NotNull OrderSide side,
		PositionSide positionSide,
		@NotNull OrderType type,
		@DecimalMin(value = "0", inclusive = false) BigDecimal price,
		@DecimalMin(value = "0", inclusive = false) BigDecimal stopPrice,
		@NotNull @DecimalMin(value = "0", inclusive = false) BigDecimal quantity,
		QuantityUnit quantityUnit,
		TimeInForce timeInForce,
		WorkingType workingType,
		boolean reduceOnly,
		BigDecimal callbackRate,
		@Valid Exit takeProfit,
		@Valid Exit stopLoss) {

	public enum QuantityUnit {
		BASE, QUOTE
	}

	public record Exit(@NotNull @DecimalMin(value = "0", inclusive = false) BigDecimal stopPrice) {
	}

	/**
	 * QUOTE(USDT) 단위 수량은 가격 기준으로 BASE 로 환산. 시장가는 기준가가 없으므로 BASE 만 허용
	 * (TODO: 마크가 캐시 도입 후 시장가 QUOTE 지원)
	 */
	public PlaceOrderCommand toCommand() {
		BigDecimal qty = quantity;
		if (quantityUnit == QuantityUnit.QUOTE) {
			if (price == null) {
				throw new com.trading.view.common.error.BusinessException(
						com.trading.view.common.error.ErrorCode.VALIDATION_FAILED, "시장가 주문은 코인 수량으로 입력해주세요");
			}
			qty = quantity.divide(price, 18, java.math.RoundingMode.DOWN);
		}
		return new PlaceOrderCommand(symbol.trim().toUpperCase(), side, positionSide, type, price, stopPrice, qty,
				timeInForce, workingType, reduceOnly, callbackRate,
				takeProfit != null ? takeProfit.stopPrice() : null,
				stopLoss != null ? stopLoss.stopPrice() : null,
				OrderSource.MANUAL, null);
	}
}

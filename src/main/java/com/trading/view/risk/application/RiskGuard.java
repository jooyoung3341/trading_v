package com.trading.view.risk.application;

import java.math.BigDecimal;

import com.trading.view.account.domain.ExchangeAccount;
import com.trading.view.common.type.OrderSource;
import com.trading.view.exchange.dto.ExPlaceOrderRequest;
import com.trading.view.market.domain.FuturesSymbol;

/**
 * 모든 주문(수동/봇/시스템)이 거래소 전송 전에 통과해야 하는 리스크 게이트.
 * 위반 시 BusinessException(RISK_REJECTED | KILL_SWITCH_ACTIVE) 을 던진다.
 * Phase 2 에서 risk_rule / kill_switch 테이블 기반 구현으로 교체.
 */
public interface RiskGuard {

	void check(OrderContext ctx);

	record OrderContext(ExchangeAccount account, FuturesSymbol symbol, ExPlaceOrderRequest request,
			BigDecimal referencePrice, OrderSource source, Long botId, boolean hasStopLoss) {

		/** 명목가 = 기준가 × 수량 (시장가는 referencePrice 가 마크가) */
		public BigDecimal notional() {
			BigDecimal price = request.price() != null ? request.price() : referencePrice;
			if (price == null || request.quantity() == null) {
				return BigDecimal.ZERO;
			}
			return price.multiply(request.quantity());
		}
	}
}

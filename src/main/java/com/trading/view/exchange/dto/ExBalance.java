package com.trading.view.exchange.dto;

import java.math.BigDecimal;

public record ExBalance(
		String asset,
		BigDecimal walletBalance,
		BigDecimal unrealizedPnl,
		BigDecimal marginBalance,
		BigDecimal availableBalance,
		BigDecimal totalInitialMargin,
		BigDecimal totalMaintMargin) {
}

package com.trading.view.trading.application;

import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.util.List;

import org.springframework.stereotype.Service;

import com.trading.view.account.application.ExchangeAccountService;
import com.trading.view.account.domain.ExchangeAccount;
import com.trading.view.common.type.Direction;
import com.trading.view.exchange.ExchangeClientRegistry;
import com.trading.view.exchange.dto.ExBalance;
import com.trading.view.exchange.dto.ExPosition;

/**
 * Phase 1: 거래소 REST 로 실시간 조회.
 * TODO(Phase 1): User Data Stream(ACCOUNT_UPDATE) → futures_position 동기화 + 30초 Reconcile, 조회는 DB 기준으로 전환
 */
@Service
public class PositionService {

	private final ExchangeAccountService accountService;
	private final ExchangeClientRegistry clients;

	public PositionService(ExchangeAccountService accountService, ExchangeClientRegistry clients) {
		this.accountService = accountService;
		this.clients = clients;
	}

	public List<PositionView> positions(ExchangeAccount account) {
		if (account.getEnvironment() == ExchangeAccount.Environment.PAPER) {
			return List.of();
		}
		return clients.get(account.getExchange()).fetchPositions(accountService.credentialOf(account)).stream()
				.map(PositionService::toView)
				.toList();
	}

	public ExBalance balance(ExchangeAccount account) {
		if (account.getEnvironment() == ExchangeAccount.Environment.PAPER) {
			return null;
		}
		return clients.get(account.getExchange()).fetchBalance(accountService.credentialOf(account));
	}

	static PositionView toView(ExPosition p) {
		Direction dir = p.positionAmt().signum() >= 0 ? Direction.LONG : Direction.SHORT;
		BigDecimal qty = p.positionAmt().abs();
		BigDecimal initialMargin = p.initialMargin();
		if ((initialMargin == null || initialMargin.signum() == 0) && p.leverage() != null && p.leverage() > 0) {
			initialMargin = p.notional().abs().divide(BigDecimal.valueOf(p.leverage()), 8, RoundingMode.HALF_UP);
		}
		BigDecimal roe = initialMargin != null && initialMargin.signum() > 0
				? p.unrealizedPnl().multiply(BigDecimal.valueOf(100)).divide(initialMargin, 2, RoundingMode.HALF_UP)
				: null;
		BigDecimal liqDistance = null;
		if (p.liquidationPrice() != null && p.liquidationPrice().signum() > 0 && p.markPrice().signum() > 0) {
			liqDistance = p.markPrice().subtract(p.liquidationPrice()).abs()
					.multiply(BigDecimal.valueOf(100))
					.divide(p.markPrice(), new MathContext(6))
					.setScale(2, RoundingMode.HALF_UP);
		}
		return new PositionView(p.symbol(), p.positionSide().name(), dir.name(), qty, p.entryPrice(),
				p.breakEvenPrice(), p.markPrice(), p.liquidationPrice(), liqDistance, p.leverage(),
				p.marginType() != null ? p.marginType().name() : null, p.notional().abs(), initialMargin,
				p.unrealizedPnl(), roe);
	}

	public record PositionView(String symbol, String positionSide, String direction, BigDecimal quantity,
			BigDecimal entryPrice, BigDecimal breakEvenPrice, BigDecimal markPrice, BigDecimal liquidationPrice,
			BigDecimal liquidationDistancePct, Integer leverage, String marginType, BigDecimal notional,
			BigDecimal initialMargin, BigDecimal unrealizedPnl, BigDecimal roePct) {
	}
}

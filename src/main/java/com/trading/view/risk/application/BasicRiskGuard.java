package com.trading.view.risk.application;

import java.util.Map;

import org.springframework.stereotype.Component;

import com.trading.view.common.error.BusinessException;
import com.trading.view.common.error.ErrorCode;

/**
 * Phase 1 최소 리스크 게이트: 계정 상태 / 심볼 거래 가능 여부만 검사.
 * TODO(Phase 2): kill_switch, risk_rule(일손실·레버리지·명목가·포지션수·SL 필수·쿨다운), risk_event 기록
 */
@Component
public class BasicRiskGuard implements RiskGuard {

	@Override
	public void check(OrderContext ctx) {
		if (!ctx.account().isTradable()) {
			throw new BusinessException(ErrorCode.INVALID_STATE, "거래할 수 없는 계정 상태입니다: " + ctx.account().getStatus());
		}
		if (!ctx.symbol().isTrading()) {
			throw new BusinessException(ErrorCode.RISK_REJECTED, "거래 가능한 심볼이 아닙니다",
					Map.of("ruleCode", "SYMBOL_NOT_ALLOWED", "status", ctx.symbol().getStatus()));
		}
	}
}

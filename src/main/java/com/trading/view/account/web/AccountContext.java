package com.trading.view.account.web;

import java.util.List;

import org.springframework.stereotype.Component;

import com.trading.view.account.application.ExchangeAccountService;
import com.trading.view.account.domain.ExchangeAccount;
import com.trading.view.common.error.BusinessException;
import com.trading.view.common.error.ErrorCode;

import jakarta.servlet.http.HttpSession;

/** 세션에 보관된 "현재 선택 계정" (헤더 계정 드롭다운) */
@Component
public class AccountContext {

	private static final String SESSION_KEY = "tv.selectedAccountId";

	private final ExchangeAccountService accountService;

	public AccountContext(ExchangeAccountService accountService) {
		this.accountService = accountService;
	}

	public void select(HttpSession session, Long accountId) {
		accountService.get(accountId); // 존재 확인
		session.setAttribute(SESSION_KEY, accountId);
	}

	/** 선택값이 없거나 무효하면 첫 번째 계정. 계정이 없으면 null */
	public ExchangeAccount current(HttpSession session, List<ExchangeAccount> accounts) {
		Object selected = session.getAttribute(SESSION_KEY);
		if (selected instanceof Long id) {
			for (ExchangeAccount a : accounts) {
				if (a.getId().equals(id)) {
					return a;
				}
			}
		}
		return accounts.isEmpty() ? null : accounts.get(0);
	}

	/** accountId 파라미터가 없으면 세션 선택 계정 사용 */
	public ExchangeAccount resolve(HttpSession session, Long accountId) {
		if (accountId != null) {
			return accountService.get(accountId);
		}
		ExchangeAccount current = current(session, accountService.list());
		if (current == null) {
			throw new BusinessException(ErrorCode.NOT_FOUND, "등록된 거래소 계정이 없습니다");
		}
		return current;
	}
}

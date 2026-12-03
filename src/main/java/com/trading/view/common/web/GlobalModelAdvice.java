package com.trading.view.common.web;

import java.util.List;

import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.ModelAttribute;

import com.trading.view.account.application.ExchangeAccountService;
import com.trading.view.account.domain.ExchangeAccount;
import com.trading.view.account.web.AccountContext;
import com.trading.view.account.web.AccountResponse;

import jakarta.servlet.http.HttpServletRequest;

/** 모든 페이지(@Controller)에 헤더/사이드바 렌더링용 공통 모델을 넣는다. */
@ControllerAdvice(annotations = Controller.class)
public class GlobalModelAdvice {

	private final ExchangeAccountService accountService;
	private final AccountContext accountContext;

	public GlobalModelAdvice(ExchangeAccountService accountService, AccountContext accountContext) {
		this.accountService = accountService;
		this.accountContext = accountContext;
	}

	@ModelAttribute
	public void addCommonAttributes(Model model, HttpServletRequest request) {
		model.addAttribute("requestUri", request.getRequestURI());
		List<ExchangeAccount> accounts = accountService.list();
		ExchangeAccount current = accountContext.current(request.getSession(), accounts);
		model.addAttribute("myAccounts", accounts.stream().map(AccountResponse::from).toList());
		model.addAttribute("currentAccount", current != null ? AccountResponse.from(current) : null);
	}
}

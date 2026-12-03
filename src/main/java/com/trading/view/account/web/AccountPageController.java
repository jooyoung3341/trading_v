package com.trading.view.account.web;

import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;

import com.trading.view.account.application.ExchangeAccountService;

/** SCR-ACC-001 */
@Controller
public class AccountPageController {

	private final ExchangeAccountService accountService;

	public AccountPageController(ExchangeAccountService accountService) {
		this.accountService = accountService;
	}

	@GetMapping("/accounts")
	public String index(Model model) {
		model.addAttribute("accountList", accountService.list().stream().map(AccountResponse::from).toList());
		return "account/exchange-accounts";
	}
}

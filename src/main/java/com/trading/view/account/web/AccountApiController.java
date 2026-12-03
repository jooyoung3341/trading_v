package com.trading.view.account.web;

import java.util.List;
import java.util.Map;

import org.springframework.http.HttpStatus;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import com.trading.view.account.application.ExchangeAccountService;
import com.trading.view.account.application.ExchangeAccountService.ConnectionTestResult;
import com.trading.view.common.response.ApiResponse;

import jakarta.servlet.http.HttpSession;

/** API-ACC-* (docs/design/05-api-spec.md §3.2) */
@RestController
@RequestMapping("/api/v1")
public class AccountApiController {

	private final ExchangeAccountService accountService;
	private final AccountContext accountContext;

	public AccountApiController(ExchangeAccountService accountService, AccountContext accountContext) {
		this.accountService = accountService;
		this.accountContext = accountContext;
	}

	@GetMapping("/accounts")
	public ApiResponse<List<AccountResponse>> list() {
		return ApiResponse.ok(accountService.list().stream().map(AccountResponse::from).toList());
	}

	@PostMapping("/accounts")
	@ResponseStatus(HttpStatus.CREATED)
	public ApiResponse<AccountResponse> register(@Validated @RequestBody RegisterAccountRequest req) {
		return ApiResponse.ok(AccountResponse.from(accountService.register(req.toCommand())));
	}

	@PostMapping("/accounts/{id}/test")
	public ApiResponse<ConnectionTestResult> test(@PathVariable Long id) {
		return ApiResponse.ok(accountService.test(id));
	}

	@DeleteMapping("/accounts/{id}")
	public ApiResponse<Void> delete(@PathVariable Long id) {
		accountService.delete(id);
		return ApiResponse.ok();
	}

	/** 헤더의 현재 계정 선택 변경 */
	@PostMapping("/session/account")
	public ApiResponse<Void> selectAccount(HttpSession session, @RequestBody Map<String, Long> body) {
		accountContext.select(session, body.get("accountId"));
		return ApiResponse.ok();
	}
}

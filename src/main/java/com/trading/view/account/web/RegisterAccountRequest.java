package com.trading.view.account.web;

import java.math.BigDecimal;

import com.trading.view.account.application.ExchangeAccountService.RegisterAccountCommand;
import com.trading.view.account.domain.ExchangeAccount;
import com.trading.view.exchange.ExchangeType;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/** API-ACC-002 */
public record RegisterAccountRequest(
		@NotBlank @Size(max = 50) String alias,
		@NotNull ExchangeType exchange,
		@NotNull ExchangeAccount.Environment environment,
		@Size(max = 128) String apiKey,
		@Size(max = 128) String apiSecret,
		BigDecimal paperInitialBalance) {

	public RegisterAccountCommand toCommand() {
		return new RegisterAccountCommand(alias.trim(), exchange, environment, apiKey, apiSecret, paperInitialBalance);
	}
}

package com.trading.view.account.web;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;

import com.trading.view.account.domain.ExchangeAccount;

/** 화면/REST 노출용. 암호화된 키 원문은 절대 포함하지 않는다. */
public record AccountResponse(Long id, String alias, String exchange, String environment, String apiKeyMasked,
		String permissions, String positionMode, String status, String statusMessage, Instant lastSyncedAt,
		String lastSyncedAtText) {

	// TODO: user_setting.timezone 적용
	private static final DateTimeFormatter DISPLAY = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")
			.withZone(ZoneId.of("Asia/Seoul"));

	public static AccountResponse from(ExchangeAccount a) {
		return new AccountResponse(a.getId(), a.getAlias(), a.getExchange().name(), a.getEnvironment().name(),
				a.getApiKeyMasked(), a.getPermissions(), a.getPositionMode().name(), a.getStatus().name(),
				a.getStatusMessage(), a.getLastSyncedAt(),
				a.getLastSyncedAt() != null ? DISPLAY.format(a.getLastSyncedAt()) : "-");
	}
}

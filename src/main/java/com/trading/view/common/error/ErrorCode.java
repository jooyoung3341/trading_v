package com.trading.view.common.error;

import org.springframework.http.HttpStatus;

/**
 * docs/design/05-api-spec.md §1.2
 */
public enum ErrorCode {

	INVALID_REQUEST(HttpStatus.BAD_REQUEST, "잘못된 요청입니다"),
	VALIDATION_FAILED(HttpStatus.BAD_REQUEST, "입력값을 확인해주세요"),
	INVALID_TICK_SIZE(HttpStatus.BAD_REQUEST, "가격 단위가 올바르지 않습니다"),
	INVALID_STEP_SIZE(HttpStatus.BAD_REQUEST, "수량 단위가 올바르지 않습니다"),
	MIN_NOTIONAL(HttpStatus.BAD_REQUEST, "최소 주문 금액 미만입니다"),

	NOT_FOUND(HttpStatus.NOT_FOUND, "대상을 찾을 수 없습니다"),

	DUPLICATE(HttpStatus.CONFLICT, "이미 존재합니다"),
	INVALID_STATE(HttpStatus.CONFLICT, "현재 상태에서 수행할 수 없습니다"),
	BOT_SYMBOL_CONFLICT(HttpStatus.CONFLICT, "동일 심볼에 실행 중인 LIVE 봇이 있습니다"),

	RISK_REJECTED(HttpStatus.UNPROCESSABLE_CONTENT, "리스크 규칙에 의해 거절되었습니다"),
	KILL_SWITCH_ACTIVE(HttpStatus.UNPROCESSABLE_CONTENT, "킬스위치가 활성화되어 있습니다"),
	API_KEY_INVALID(HttpStatus.UNPROCESSABLE_CONTENT, "API 키가 유효하지 않습니다"),
	API_KEY_WITHDRAW_ENABLED(HttpStatus.UNPROCESSABLE_CONTENT, "출금 권한이 있는 API 키는 등록할 수 없습니다"),
	MAINNET_NOT_ALLOWED(HttpStatus.UNPROCESSABLE_CONTENT, "현재 환경에서는 MAINNET 계정을 등록할 수 없습니다"),

	TOO_MANY_REQUESTS(HttpStatus.TOO_MANY_REQUESTS, "요청이 너무 많습니다"),

	EXCHANGE_ERROR(HttpStatus.BAD_GATEWAY, "거래소 오류"),
	EXCHANGE_UNAVAILABLE(HttpStatus.SERVICE_UNAVAILABLE, "거래소에 연결할 수 없습니다"),
	EXCHANGE_TIMEOUT(HttpStatus.GATEWAY_TIMEOUT, "거래소 응답 시간 초과"),

	INTERNAL_ERROR(HttpStatus.INTERNAL_SERVER_ERROR, "서버 오류가 발생했습니다");

	private final HttpStatus status;
	private final String defaultMessage;

	ErrorCode(HttpStatus status, String defaultMessage) {
		this.status = status;
		this.defaultMessage = defaultMessage;
	}

	public HttpStatus status() {
		return status;
	}

	public String defaultMessage() {
		return defaultMessage;
	}
}

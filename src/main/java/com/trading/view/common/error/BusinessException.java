package com.trading.view.common.error;

import java.util.Map;

public class BusinessException extends RuntimeException {

	private final ErrorCode errorCode;
	private final Map<String, Object> detail;

	public BusinessException(ErrorCode errorCode) {
		this(errorCode, errorCode.defaultMessage(), null);
	}

	public BusinessException(ErrorCode errorCode, String message) {
		this(errorCode, message, null);
	}

	public BusinessException(ErrorCode errorCode, String message, Map<String, Object> detail) {
		super(message);
		this.errorCode = errorCode;
		this.detail = detail;
	}

	public ErrorCode getErrorCode() {
		return errorCode;
	}

	public Map<String, Object> getDetail() {
		return detail;
	}
}

package com.trading.view.common.error;

import java.util.List;
import java.util.Map;

public record ErrorBody(String code, String message, Map<String, Object> detail, List<FieldError> fieldErrors,
		ExchangeError exchangeError) {

	public record FieldError(String field, String message) {
	}

	public record ExchangeError(String exchange, Integer code, String msg) {
	}

	public static ErrorBody of(ErrorCode code, String message) {
		return new ErrorBody(code.name(), message, null, null, null);
	}
}

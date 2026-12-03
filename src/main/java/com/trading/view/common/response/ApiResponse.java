package com.trading.view.common.response;

import java.time.Instant;

import com.trading.view.common.error.ErrorBody;

/**
 * 모든 REST 응답의 공통 포맷. (docs/design/05-api-spec.md §1.1)
 */
public record ApiResponse<T>(boolean success, T data, ErrorBody error, Instant timestamp) {

	public static <T> ApiResponse<T> ok(T data) {
		return new ApiResponse<>(true, data, null, Instant.now());
	}

	public static ApiResponse<Void> ok() {
		return new ApiResponse<>(true, null, null, Instant.now());
	}

	public static <T> ApiResponse<T> fail(ErrorBody error) {
		return new ApiResponse<>(false, null, error, Instant.now());
	}
}

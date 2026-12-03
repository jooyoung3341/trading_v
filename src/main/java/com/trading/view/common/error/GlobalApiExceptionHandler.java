package com.trading.view.common.error;

import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import com.trading.view.common.response.ApiResponse;
import com.trading.view.exchange.ExchangeException;

/**
 * REST 컨트롤러(@RestController) 전용 예외 처리. 페이지 컨트롤러는 templates/error/*.html 이 처리한다.
 */
@RestControllerAdvice(annotations = org.springframework.web.bind.annotation.RestController.class)
public class GlobalApiExceptionHandler {

	private static final Logger log = LoggerFactory.getLogger(GlobalApiExceptionHandler.class);

	@ExceptionHandler(BusinessException.class)
	public ResponseEntity<ApiResponse<Void>> handleBusiness(BusinessException e) {
		ErrorCode code = e.getErrorCode();
		ErrorBody body = new ErrorBody(code.name(), e.getMessage(), e.getDetail(), null, null);
		return ResponseEntity.status(code.status()).body(ApiResponse.fail(body));
	}

	@ExceptionHandler(ExchangeException.class)
	public ResponseEntity<ApiResponse<Void>> handleExchange(ExchangeException e) {
		ErrorCode code = e.isTimeout() ? ErrorCode.EXCHANGE_TIMEOUT
				: e.getHttpStatus() == 0 ? ErrorCode.EXCHANGE_UNAVAILABLE : ErrorCode.EXCHANGE_ERROR;
		ErrorBody body = new ErrorBody(code.name(), e.getMessage(), null, null,
				new ErrorBody.ExchangeError(e.getExchange().name(), e.getExchangeCode(), e.getExchangeMessage()));
		return ResponseEntity.status(code.status()).body(ApiResponse.fail(body));
	}

	@ExceptionHandler(MethodArgumentNotValidException.class)
	public ResponseEntity<ApiResponse<Void>> handleValidation(MethodArgumentNotValidException e) {
		List<ErrorBody.FieldError> fields = e.getBindingResult().getFieldErrors().stream()
				.map(f -> new ErrorBody.FieldError(f.getField(), f.getDefaultMessage()))
				.toList();
		ErrorBody body = new ErrorBody(ErrorCode.VALIDATION_FAILED.name(), ErrorCode.VALIDATION_FAILED.defaultMessage(),
				null, fields, null);
		return ResponseEntity.badRequest().body(ApiResponse.fail(body));
	}

	@ExceptionHandler(Exception.class)
	public ResponseEntity<ApiResponse<Void>> handleUnknown(Exception e) {
		log.error("Unhandled API exception", e);
		return ResponseEntity.status(ErrorCode.INTERNAL_ERROR.status())
				.body(ApiResponse.fail(ErrorBody.of(ErrorCode.INTERNAL_ERROR, ErrorCode.INTERNAL_ERROR.defaultMessage())));
	}
}

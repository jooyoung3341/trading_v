package com.trading.view.exchange;

/**
 * 거래소 호출 실패. httpStatus=0 은 네트워크 오류(연결 불가), timeout=true 는 응답 시간 초과.
 * 주문 생성에서 timeout 이 발생하면 주문 상태는 미확정(UNKNOWN)이므로 재시도하지 말고 조회로 확정해야 한다.
 */
public class ExchangeException extends RuntimeException {

	private final ExchangeType exchange;
	private final int httpStatus;
	private final Integer exchangeCode;
	private final String exchangeMessage;
	private final boolean timeout;

	public ExchangeException(ExchangeType exchange, int httpStatus, Integer exchangeCode, String exchangeMessage,
			boolean timeout, Throwable cause) {
		super(format(exchange, exchangeCode, exchangeMessage), cause);
		this.exchange = exchange;
		this.httpStatus = httpStatus;
		this.exchangeCode = exchangeCode;
		this.exchangeMessage = exchangeMessage;
		this.timeout = timeout;
	}

	private static String format(ExchangeType exchange, Integer code, String msg) {
		return "[" + exchange + (code != null ? " " + code : "") + "] " + (msg != null ? msg : "unknown error");
	}

	public ExchangeType getExchange() {
		return exchange;
	}

	public int getHttpStatus() {
		return httpStatus;
	}

	public Integer getExchangeCode() {
		return exchangeCode;
	}

	public String getExchangeMessage() {
		return exchangeMessage;
	}

	public boolean isTimeout() {
		return timeout;
	}

	/** 4xx: 거래소가 요청을 명확히 거절(재시도 무의미) */
	public boolean isRejected() {
		return httpStatus >= 400 && httpStatus < 500;
	}
}

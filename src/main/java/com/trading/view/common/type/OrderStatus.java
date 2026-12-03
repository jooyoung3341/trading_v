package com.trading.view.common.type;

public enum OrderStatus {
	PENDING_SUBMIT, NEW, PARTIALLY_FILLED, FILLED, CANCELED, REJECTED, EXPIRED, UNKNOWN;

	public boolean isOpen() {
		return this == PENDING_SUBMIT || this == NEW || this == PARTIALLY_FILLED || this == UNKNOWN;
	}

	public boolean isFinal() {
		return this == FILLED || this == CANCELED || this == REJECTED || this == EXPIRED;
	}
}

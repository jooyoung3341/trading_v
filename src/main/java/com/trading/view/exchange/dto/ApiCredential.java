package com.trading.view.exchange.dto;

/**
 * 복호화된 API 자격증명. 로그/toString 에 노출되지 않도록 toString 을 재정의한다.
 * 메모리에 오래 보관하지 말고 요청 단위로 생성해서 사용한다.
 */
public record ApiCredential(String apiKey, String apiSecret, boolean testnet) {

	@Override
	public String toString() {
		return "ApiCredential[apiKey=" + mask(apiKey) + ", testnet=" + testnet + "]";
	}

	public static String mask(String key) {
		if (key == null || key.length() < 8) {
			return "****";
		}
		return key.substring(0, 4) + "****" + key.substring(key.length() - 4);
	}
}

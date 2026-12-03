package com.trading.view.exchange.binance;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.HexFormat;
import java.util.Map;
import java.util.StringJoiner;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/** Binance SIGNED 엔드포인트용 HMAC-SHA256 서명 */
final class BinanceSigner {

	private BinanceSigner() {
	}

	/** 파라미터 순서를 유지한 쿼리 문자열 (null 값 제외) */
	static String toQuery(Map<String, ?> params) {
		StringJoiner joiner = new StringJoiner("&");
		params.forEach((k, v) -> {
			if (v != null) {
				joiner.add(k + "=" + URLEncoder.encode(String.valueOf(v), StandardCharsets.UTF_8));
			}
		});
		return joiner.toString();
	}

	static String sign(String query, String secret) {
		try {
			Mac mac = Mac.getInstance("HmacSHA256");
			mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
			return HexFormat.of().formatHex(mac.doFinal(query.getBytes(StandardCharsets.UTF_8)));
		}
		catch (GeneralSecurityException e) {
			throw new IllegalStateException("HMAC 서명 실패", e);
		}
	}
}

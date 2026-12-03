package com.trading.view.exchange.binance;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * @param marketStreamPath 공개 시장 스트림(kline/aggTrade/markPrice) combined 경로.
 *                         Binance 가 라우팅을 분리하여 현재 "/market/stream" (구 "/stream" 은 연결만 되고 데이터 없음)
 */
@ConfigurationProperties(prefix = "tv.exchange.binance")
public record BinanceProperties(
		String restBaseUrl,
		String testnetRestBaseUrl,
		String wsBaseUrl,
		String testnetWsBaseUrl,
		String marketStreamPath,
		long recvWindow,
		int connectTimeoutMs,
		int readTimeoutMs) {
}

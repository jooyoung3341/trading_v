package com.trading.view.exchange.binance;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.LinkedHashMap;
import java.util.Map;

import org.junit.jupiter.api.Test;

class BinanceSignerTest {

	/** Binance 공식 문서의 SIGNED 예제 벡터 */
	@Test
	void signsLikeBinanceDocumentationExample() {
		String secret = "NhqPtmdSJYdKjVHjA7PZj4Mge3R5YNiP1e3UZjInClVN65XAbvqqM6A7H5fATj0j";
		String query = "symbol=LTCBTC&side=BUY&type=LIMIT&timeInForce=GTC&quantity=1&price=0.1"
				+ "&recvWindow=5000&timestamp=1499827319559";
		assertThat(BinanceSigner.sign(query, secret))
				.isEqualTo("c8db56825ae71d6d79447849e617115f4a920fa2acdcab2b053c4b2838bd6b71");
	}

	@Test
	void queryKeepsOrderAndSkipsNulls() {
		Map<String, Object> p = new LinkedHashMap<>();
		p.put("symbol", "BTCUSDT");
		p.put("price", null);
		p.put("newClientOrderId", "tv-3-abc");
		p.put("timestamp", 1L);
		assertThat(BinanceSigner.toQuery(p)).isEqualTo("symbol=BTCUSDT&newClientOrderId=tv-3-abc&timestamp=1");
	}
}

package com.trading.view.market.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.Instant;

import org.junit.jupiter.api.Test;

import com.trading.view.exchange.ExchangeType;
import com.trading.view.exchange.dto.ExSymbol;

class FuturesSymbolTest {

	static FuturesSymbol btc() {
		FuturesSymbol s = new FuturesSymbol(ExchangeType.BINANCE_FUTURES, "BTCUSDT");
		s.apply(new ExSymbol("BTCUSDT", "BTC", "USDT", "USDT", "PERPETUAL", Instant.ofEpochMilli(4133404800000L),
				"TRADING", new BigDecimal("0.10"), new BigDecimal("0.001"), new BigDecimal("0.001"),
				new BigDecimal("1000"), new BigDecimal("0.001"), new BigDecimal("120"), new BigDecimal("100"), 2, 3,
				new BigDecimal("1.05"), new BigDecimal("0.95"), Instant.ofEpochMilli(1569398400000L)));
		return s;
	}

	@Test
	void floorsPriceToTickSize() {
		assertThat(btc().normalizePrice(new BigDecimal("97410.57"))).isEqualByComparingTo("97410.5");
	}

	@Test
	void floorsQuantityToStepSize() {
		assertThat(btc().normalizeQty(new BigDecimal("0.0129"), false)).isEqualByComparingTo("0.012");
	}

	@Test
	void tradingStatusIsRecognized() {
		assertThat(btc().isTrading()).isTrue();
	}
}

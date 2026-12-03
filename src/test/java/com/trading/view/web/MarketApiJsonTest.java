package com.trading.view.web;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import com.trading.view.account.application.ExchangeAccountService;
import com.trading.view.account.web.AccountContext;
import com.trading.view.common.config.JacksonConfig;
import com.trading.view.exchange.ExchangeType;
import com.trading.view.exchange.dto.ExSymbol;
import com.trading.view.market.application.MarketService;
import com.trading.view.market.domain.FuturesSymbol;
import com.trading.view.market.web.MarketApiController;

/** API 응답 규약: BigDecimal → plain 문자열, ApiResponse 래핑 */
@WebMvcTest(controllers = MarketApiController.class)
@Import(JacksonConfig.class)
class MarketApiJsonTest {

	@Autowired
	MockMvc mvc;

	@MockitoBean
	MarketService marketService;
	@MockitoBean
	ExchangeAccountService accountService; // GlobalModelAdvice 의존성
	@MockitoBean
	AccountContext accountContext;

	@Test
	void decimalsAreSerializedAsPlainStrings() throws Exception {
		FuturesSymbol btc = new FuturesSymbol(ExchangeType.BINANCE_FUTURES, "BTCUSDT");
		btc.apply(new ExSymbol("BTCUSDT", "BTC", "USDT", "USDT", "PERPETUAL", null, "TRADING",
				new BigDecimal("0.10"), new BigDecimal("0.00100"), new BigDecimal("1E-3"), new BigDecimal("1000"),
				new BigDecimal("0.001"), new BigDecimal("120"), new BigDecimal("100"), 2, 3, null, null, null));
		given(marketService.tradableSymbols(any())).willReturn(List.of(btc));

		mvc.perform(get("/api/v1/market/symbols"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.success").value(true))
				.andExpect(jsonPath("$.data[0].tickSize").value("0.1"))
				.andExpect(jsonPath("$.data[0].stepSize").value("0.001"))
				.andExpect(jsonPath("$.data[0].minQty").value("0.001"))
				.andExpect(jsonPath("$.data[0].pricePrecision").value(2));
	}
}

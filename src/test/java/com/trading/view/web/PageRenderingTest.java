package com.trading.view.web;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.BDDMockito.given;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

import org.hamcrest.Matchers;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import com.trading.view.account.application.ExchangeAccountService;
import com.trading.view.account.web.AccountContext;
import com.trading.view.dashboard.web.DashboardController;
import com.trading.view.exchange.ExchangeType;
import com.trading.view.exchange.dto.ExSymbol;
import com.trading.view.market.application.MarketService;
import com.trading.view.market.domain.FuturesSymbol;
import com.trading.view.market.today.TodayCoinPageController;
import com.trading.view.trading.web.TradePageController;

/** DB 없이 Thymeleaf 템플릿(레이아웃 + 3분할) 렌더링 검증. 로그인 없이 바로 접근 가능해야 한다. */
@WebMvcTest(controllers = { TradePageController.class, DashboardController.class, TodayCoinPageController.class })
class PageRenderingTest {

	@Autowired
	MockMvc mvc;

	@MockitoBean
	MarketService marketService;
	@MockitoBean
	ExchangeAccountService accountService;
	@MockitoBean
	AccountContext accountContext;

	@Test
	void terminalRendersChartOnlyWithoutLogin() throws Exception {
		FuturesSymbol btc = new FuturesSymbol(ExchangeType.BINANCE_FUTURES, "BTCUSDT");
		btc.apply(new ExSymbol("BTCUSDT", "BTC", "USDT", "USDT", "PERPETUAL", null, "TRADING", new BigDecimal("0.10"),
				new BigDecimal("0.001"), new BigDecimal("0.001"), new BigDecimal("1000"), new BigDecimal("0.001"),
				new BigDecimal("120"), new BigDecimal("100"), 2, 3, null, null, Instant.now()));
		given(marketService.getSymbol(any(), anyString())).willReturn(btc);
		given(accountService.list()).willReturn(List.of());

		mvc.perform(get("/trade/BTCUSDT"))
				.andExpect(status().isOk())
				.andExpect(content().string(Matchers.containsString("class=\"chart-grid\"")))
				.andExpect(content().string(Matchers.containsString("id=\"chartPaneTpl\"")))
				.andExpect(content().string(Matchers.containsString("data-pane=\"1\"")))
				.andExpect(content().string(Matchers.containsString("data-price-precision=\"2\"")))
				.andExpect(content().string(Matchers.containsString("stompjs")))
				// 주문/호가 패널, 포지션/미체결 패널 제거됨
				.andExpect(content().string(Matchers.not(Matchers.containsString("orderForm"))))
				.andExpect(content().string(Matchers.not(Matchers.containsString("positionRows"))))
				.andExpect(content().string(Matchers.not(Matchers.containsString("로그아웃"))));
	}

	@Test
	void dashboardRendersWithoutLogin() throws Exception {
		given(accountService.list()).willReturn(List.of());
		mvc.perform(get("/dashboard")).andExpect(status().isOk())
				.andExpect(content().string(Matchers.containsString("트레이딩 터미널")));
	}

	@Test
	void todayCoinsPageRenders() throws Exception {
		given(accountService.list()).willReturn(List.of());
		mvc.perform(get("/today-coins")).andExpect(status().isOk())
				.andExpect(content().string(Matchers.containsString("id=\"tcTable\"")))
				.andExpect(content().string(Matchers.containsString("today-coins.js")))
				// 사이드바 트레이딩 메뉴에 "오늘의 코인" 링크
				.andExpect(content().string(Matchers.containsString("href=\"/today-coins\"")));
	}

	@Test
	void loginAndSignupNoLongerExist() throws Exception {
		mvc.perform(get("/login")).andExpect(status().isNotFound());
		mvc.perform(get("/signup")).andExpect(status().isNotFound());
	}
}

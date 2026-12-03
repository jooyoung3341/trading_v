package com.trading.view.trading.web;

import java.util.List;

import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;

import com.trading.view.common.error.BusinessException;
import com.trading.view.exchange.ExchangeType;
import com.trading.view.market.application.MarketService;
import com.trading.view.market.web.SymbolResponse;

/**
 * SCR-TRD-001 트레이딩 터미널 (3분할: 상단 좌 차트 / 상단 우 호가·주문 / 하단 포지션·주문 탭)
 */
@Controller
public class TradePageController {

	private static final String DEFAULT_SYMBOL = "BTCUSDT"; // TODO: user_setting.default_symbol

	private final MarketService marketService;

	public TradePageController(MarketService marketService) {
		this.marketService = marketService;
	}

	@GetMapping("/trade")
	public String defaultTerminal() {
		return "redirect:/trade/" + DEFAULT_SYMBOL;
	}

	@GetMapping("/trade/{symbol}")
	public String terminal(@PathVariable String symbol, Model model) {
		SymbolResponse spec;
		try {
			spec = SymbolResponse.from(marketService.getSymbol(ExchangeType.BINANCE_FUTURES, symbol));
		}
		catch (BusinessException e) {
			spec = null; // 심볼 동기화 전이거나 잘못된 심볼 → 화면에 안내
		}
		model.addAttribute("symbol", symbol.toUpperCase());
		model.addAttribute("spec", spec);
		model.addAttribute("intervals", List.of("1m", "5m", "15m", "1h", "4h", "1d"));
		return "trade/terminal";
	}
}

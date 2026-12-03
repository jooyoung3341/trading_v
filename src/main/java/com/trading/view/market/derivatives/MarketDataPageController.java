package com.trading.view.market.derivatives;

import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;

/** 시장 데이터 화면 (OI · 롱숏비율 · 테이커 · 펀딩 · 청산) — 3분할 레이아웃 */
@Controller
public class MarketDataPageController {

	@GetMapping("/market-data")
	public String defaultPage() {
		return "redirect:/market-data/BTCUSDT";
	}

	@GetMapping("/market-data/{symbol}")
	public String page(@PathVariable String symbol, Model model) {
		model.addAttribute("symbol", symbol.toUpperCase().replaceAll("[^A-Z0-9]", ""));
		return "market/market-data";
	}
}

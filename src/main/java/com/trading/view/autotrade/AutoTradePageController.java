package com.trading.view.autotrade;

import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;

/** 자동매매 화면: 전략 / 백테스트 / 봇 (데이터는 화면에서 REST 로 조회) */
@Controller
public class AutoTradePageController {

	@GetMapping("/strategies")
	public String strategies() {
		return "autotrade/strategies";
	}

	@GetMapping({ "/strategies/new", "/strategies/{id}" })
	public String strategyEdit(@PathVariable(required = false) Long id, Model model) {
		model.addAttribute("strategyId", id);
		return "autotrade/strategy-edit";
	}

	@GetMapping("/backtests")
	public String backtests() {
		return "autotrade/backtests";
	}

	@GetMapping("/backtests/new")
	public String backtestNew() {
		return "autotrade/backtest-new";
	}

	@GetMapping("/backtests/{id}")
	public String backtestResult(@PathVariable long id, Model model) {
		model.addAttribute("backtestId", id);
		return "autotrade/backtest-result";
	}

	@GetMapping("/bots")
	public String bots() {
		return "autotrade/bots";
	}

	@GetMapping("/bots/{id}")
	public String botDetail(@PathVariable long id, Model model) {
		model.addAttribute("botId", id);
		return "autotrade/bot-detail";
	}
}

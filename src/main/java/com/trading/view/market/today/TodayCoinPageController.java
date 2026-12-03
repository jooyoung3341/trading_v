package com.trading.view.market.today;

import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;

/** 오늘의 코인 화면 */
@Controller
public class TodayCoinPageController {

	@GetMapping("/today-coins")
	public String page() {
		return "market/today-coins";
	}
}

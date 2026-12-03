package com.trading.view.dashboard.web;

import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;

/**
 * SCR-DASH-001 (Phase 2 에서 자산요약/리스크/봇 카드 채움). 현재는 3분할 레이아웃 골격만 제공.
 */
@Controller
public class DashboardController {

	@GetMapping({ "/", "/dashboard" })
	public String index() {
		return "dashboard/index";
	}
}

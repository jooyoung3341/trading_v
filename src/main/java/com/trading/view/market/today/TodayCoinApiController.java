package com.trading.view.market.today;

import java.util.Map;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import com.trading.view.common.response.ApiResponse;

/** 오늘의 코인 API — 화면: /today-coins */
@RestController
public class TodayCoinApiController {

	private final TodayCoinService service;

	public TodayCoinApiController(TodayCoinService service) {
		this.service = service;
	}

	/** 요약·도미넌스·BTC/ETH 고정 + 시총 1조원 이상 거래대금 상위 30 */
	@GetMapping("/api/v1/today-coins")
	public ApiResponse<Map<String, Object>> today() {
		return ApiResponse.ok(service.today());
	}
}

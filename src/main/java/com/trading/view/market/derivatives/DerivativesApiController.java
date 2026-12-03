package com.trading.view.market.derivatives;

import java.util.Map;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.trading.view.common.response.ApiResponse;

/** 시장 데이터(파생 지표) API — 화면: /market-data */
@RestController
@RequestMapping("/api/v1/derivatives")
public class DerivativesApiController {

	private final DerivativesService service;

	public DerivativesApiController(DerivativesService service) {
		this.service = service;
	}

	/** 선택 코인 요약: OI·펀딩·롱숏 3종·테이커·베이시스·해석 */
	@GetMapping("/{symbol}/summary")
	public ApiResponse<Map<String, Object>> summary(@PathVariable String symbol) {
		return ApiResponse.ok(service.summary(symbol));
	}

	/** 선택 코인 시계열 (period: 5m~1d, 최근 30일 이내) */
	@GetMapping("/{symbol}/history")
	public ApiResponse<Map<String, Object>> history(@PathVariable String symbol,
			@RequestParam(defaultValue = "1h") String period, @RequestParam(defaultValue = "500") int limit) {
		return ApiResponse.ok(service.history(symbol, period, limit));
	}

	/** 거래대금 상위 코인 비교표 */
	@GetMapping("/overview")
	public ApiResponse<Map<String, Object>> overview(@RequestParam(defaultValue = "30") int top) {
		return ApiResponse.ok(service.overview(top));
	}
}

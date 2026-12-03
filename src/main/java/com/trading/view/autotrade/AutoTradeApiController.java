package com.trading.view.autotrade;

import java.util.List;
import java.util.Map;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import com.trading.view.autotrade.backtest.BacktestService;
import com.trading.view.autotrade.bot.BotRuntimeManager;
import com.trading.view.autotrade.bot.BotService;
import com.trading.view.autotrade.strategy.StrategyService;
import com.trading.view.autotrade.strategy.StrategyService.StrategyInput;
import com.trading.view.common.response.ApiResponse;

/** 자동매매 API: 전략 / 백테스트 / 봇 */
@RestController
@RequestMapping("/api/v1")
public class AutoTradeApiController {

	private final StrategyService strategies;
	private final BacktestService backtests;
	private final BotService bots;
	private final BotRuntimeManager runtime;

	public AutoTradeApiController(StrategyService strategies, BacktestService backtests, BotService bots, BotRuntimeManager runtime) {
		this.strategies = strategies;
		this.backtests = backtests;
		this.bots = bots;
		this.runtime = runtime;
	}

	// ================================================================== 전략

	@GetMapping("/strategies")
	public ApiResponse<List<Map<String, Object>>> strategies() {
		return ApiResponse.ok(strategies.list());
	}

	@GetMapping("/strategies/{id}")
	public ApiResponse<Map<String, Object>> strategy(@PathVariable long id) {
		return ApiResponse.ok(strategies.get(id));
	}

	@GetMapping("/strategies/versions/{versionId}")
	public ApiResponse<Map<String, Object>> version(@PathVariable long versionId) {
		return ApiResponse.ok(strategies.version(versionId));
	}

	@PostMapping("/strategies")
	@ResponseStatus(HttpStatus.CREATED)
	public ApiResponse<Map<String, Object>> createStrategy(@RequestBody StrategyInput in) {
		return ApiResponse.ok(Map.of("id", strategies.create(in)));
	}

	/** 수정 = 새 버전 */
	@PutMapping("/strategies/{id}")
	public ApiResponse<Map<String, Object>> updateStrategy(@PathVariable long id, @RequestBody StrategyInput in) {
		return ApiResponse.ok(Map.of("id", id, "version", strategies.update(id, in)));
	}

	@DeleteMapping("/strategies/{id}")
	public ApiResponse<Void> deleteStrategy(@PathVariable long id) {
		strategies.delete(id);
		return ApiResponse.ok();
	}

	public record PreviewRequest(StrategyInput strategy, String symbol, String interval, Map<String, Double> params) {
	}

	/** 최근 500봉에서 신호 위치 미리보기 */
	@PostMapping("/strategies/preview")
	public ApiResponse<Map<String, Object>> preview(@RequestBody PreviewRequest r) {
		return ApiResponse.ok(strategies.preview(r.strategy(), r.symbol() == null ? "BTCUSDT" : r.symbol(),
				r.interval() == null ? r.strategy().defaultInterval() : r.interval(), r.params()));
	}

	// ================================================================== 백테스트

	@PostMapping("/backtests")
	@ResponseStatus(HttpStatus.ACCEPTED)
	public ApiResponse<Map<String, Object>> createBacktest(@RequestBody BacktestService.Request r) {
		return ApiResponse.ok(Map.of("id", backtests.create(r)));
	}

	@GetMapping("/backtests")
	public ApiResponse<List<Map<String, Object>>> backtests(@RequestParam(required = false) Long strategyId) {
		return ApiResponse.ok(backtests.list(strategyId));
	}

	@GetMapping("/backtests/{id}")
	public ApiResponse<Map<String, Object>> backtest(@PathVariable long id) {
		return ApiResponse.ok(backtests.get(id));
	}

	@GetMapping("/backtests/{id}/trades")
	public ApiResponse<List<Map<String, Object>>> backtestTrades(@PathVariable long id) {
		return ApiResponse.ok(backtests.trades(id));
	}

	@GetMapping("/backtests/{id}/equity")
	public ApiResponse<List<Map<String, Object>>> backtestEquity(@PathVariable long id) {
		return ApiResponse.ok(backtests.equity(id));
	}

	@PostMapping("/backtests/{id}/cancel")
	public ApiResponse<Void> cancelBacktest(@PathVariable long id) {
		backtests.cancel(id);
		return ApiResponse.ok();
	}

	@DeleteMapping("/backtests/{id}")
	public ApiResponse<Void> deleteBacktest(@PathVariable long id) {
		backtests.delete(id);
		return ApiResponse.ok();
	}

	// ================================================================== 봇

	@GetMapping("/bots")
	public ApiResponse<List<Map<String, Object>>> bots() {
		return ApiResponse.ok(bots.list());
	}

	@GetMapping("/bots/live-accounts")
	public ApiResponse<List<Map<String, Object>>> liveAccounts() {
		return ApiResponse.ok(bots.liveAccounts());
	}

	@PostMapping("/bots")
	@ResponseStatus(HttpStatus.CREATED)
	public ApiResponse<Map<String, Object>> createBot(@RequestBody BotService.CreateRequest r) {
		return ApiResponse.ok(Map.of("id", bots.create(r)));
	}

	@GetMapping("/bots/{id}")
	public ApiResponse<Map<String, Object>> bot(@PathVariable long id) {
		Map<String, Object> d = new java.util.LinkedHashMap<>(bots.detail(id));
		d.put("running", runtime.isRunning(id));
		d.put("signals", bots.signals(id, 100));
		d.put("logs", bots.logs(id, 200));
		d.put("trades", bots.trades(id));
		return ApiResponse.ok(d);
	}

	@PostMapping("/bots/{id}/start")
	public ApiResponse<Void> startBot(@PathVariable long id) {
		runtime.start(id);
		return ApiResponse.ok();
	}

	@PostMapping("/bots/{id}/pause")
	public ApiResponse<Void> pauseBot(@PathVariable long id) {
		runtime.pause(id, null);
		return ApiResponse.ok();
	}

	@PostMapping("/bots/{id}/stop")
	public ApiResponse<Void> stopBot(@PathVariable long id, @RequestParam(defaultValue = "false") boolean closePosition) {
		runtime.stop(id, closePosition);
		return ApiResponse.ok();
	}

	@DeleteMapping("/bots/{id}")
	public ApiResponse<Void> deleteBot(@PathVariable long id) {
		if (runtime.isRunning(id)) runtime.stop(id, false);
		bots.markDeleted(id);
		return ApiResponse.ok();
	}
}

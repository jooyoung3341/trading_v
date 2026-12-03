package com.trading.view.trading.web;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import org.springframework.http.HttpStatus;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import com.trading.view.account.domain.ExchangeAccount;
import com.trading.view.account.web.AccountContext;
import com.trading.view.common.response.ApiResponse;
import com.trading.view.exchange.dto.ExBalance;
import com.trading.view.trading.application.OrderService;
import com.trading.view.trading.application.OrderService.PlaceOrderResult;
import com.trading.view.trading.application.PositionService;
import com.trading.view.trading.application.PositionService.PositionView;

import jakarta.servlet.http.HttpSession;

/** API-ORD-* / API-POS-* / API-ACC-007 */
@RestController
@RequestMapping("/api/v1")
public class TradingApiController {

	private final OrderService orderService;
	private final PositionService positionService;
	private final AccountContext accountContext;

	public TradingApiController(OrderService orderService, PositionService positionService,
			AccountContext accountContext) {
		this.orderService = orderService;
		this.positionService = positionService;
		this.accountContext = accountContext;
	}

	/** API-ORD-001 */
	@PostMapping("/orders")
	@ResponseStatus(HttpStatus.ACCEPTED)
	public ApiResponse<Map<String, Object>> place(HttpSession session, @Validated @RequestBody PlaceOrderRequest req) {
		ExchangeAccount account = accountContext.resolve(session, req.accountId());
		PlaceOrderResult r = orderService.place(account, req.toCommand());
		return ApiResponse.ok(Map.of(
				"order", OrderResponse.from(r.order()),
				"linkedOrders", r.linkedOrders().stream().map(OrderResponse::from).toList(),
				"normalized", Map.of(
						"price", r.normalizedPrice() != null ? r.normalizedPrice() : BigDecimal.ZERO,
						"quantity", r.normalizedQuantity())));
	}

	/** API-ORD-003 */
	@DeleteMapping("/orders/{id}")
	public ApiResponse<OrderResponse> cancel(@PathVariable Long id) {
		return ApiResponse.ok(OrderResponse.from(orderService.cancel(id)));
	}

	/** API-ORD-005 */
	@GetMapping("/orders/open")
	public ApiResponse<List<OrderResponse>> openOrders(HttpSession session,
			@RequestParam(required = false) Long accountId, @RequestParam(required = false) String symbol) {
		ExchangeAccount account = accountContext.resolve(session, accountId);
		return ApiResponse.ok(orderService.openOrders(account, symbol).stream().map(OrderResponse::from).toList());
	}

	/** API-POS-001 */
	@GetMapping("/positions")
	public ApiResponse<List<PositionView>> positions(HttpSession session,
			@RequestParam(required = false) Long accountId) {
		return ApiResponse.ok(positionService.positions(accountContext.resolve(session, accountId)));
	}

	/** API-ACC-007 */
	@GetMapping("/accounts/{accountId}/balance")
	public ApiResponse<ExBalance> balance(HttpSession session, @PathVariable Long accountId) {
		return ApiResponse.ok(positionService.balance(accountContext.resolve(session, accountId)));
	}
}

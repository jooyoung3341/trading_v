package com.trading.view.trading.application;

import java.math.BigDecimal;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import com.trading.view.account.application.ExchangeAccountService;
import com.trading.view.account.domain.ExchangeAccount;
import com.trading.view.common.error.BusinessException;
import com.trading.view.common.error.ErrorCode;
import com.trading.view.common.type.OrderSide;
import com.trading.view.common.type.OrderStatus;
import com.trading.view.common.type.OrderType;
import com.trading.view.common.type.PositionSide;
import com.trading.view.common.type.TimeInForce;
import com.trading.view.common.type.WorkingType;
import com.trading.view.exchange.ExchangeClient;
import com.trading.view.exchange.ExchangeClientRegistry;
import com.trading.view.exchange.ExchangeException;
import com.trading.view.exchange.dto.ApiCredential;
import com.trading.view.exchange.dto.ExOrder;
import com.trading.view.exchange.dto.ExPlaceOrderRequest;
import com.trading.view.market.application.MarketService;
import com.trading.view.market.domain.FuturesSymbol;
import com.trading.view.risk.application.RiskGuard;
import com.trading.view.trading.domain.FuturesOrder;
import com.trading.view.trading.repository.FuturesOrderRepository;

/**
 * 주문 처리 흐름 (docs/design/01-system-architecture.md §6)
 * 검증·정규화 → RiskGuard → PENDING_SUBMIT 저장(커밋) → 거래소 전송 → 상태 반영 → TP/SL 동반 주문
 * 거래소 호출은 DB 트랜잭션 밖에서 수행한다(커넥션 점유 방지).
 *
 * TODO(Phase 1): 계정+심볼 Redis 분산락, Idempotency-Key, audit_log, /user/queue/orders 푸시
 */
@Service
public class OrderService {

	private static final Logger log = LoggerFactory.getLogger(OrderService.class);
	private static final EnumSet<OrderStatus> OPEN = EnumSet.of(OrderStatus.PENDING_SUBMIT, OrderStatus.NEW,
			OrderStatus.PARTIALLY_FILLED, OrderStatus.UNKNOWN);
	private static final char[] ID_CHARS = "0123456789abcdefghijklmnopqrstuvwxyz".toCharArray();

	private final FuturesOrderRepository orderRepository;
	private final ExchangeAccountService accountService;
	private final MarketService marketService;
	private final ExchangeClientRegistry clients;
	private final RiskGuard riskGuard;
	private final TransactionTemplate tx;
	private final SecureRandom random = new SecureRandom();

	public OrderService(FuturesOrderRepository orderRepository, ExchangeAccountService accountService,
			MarketService marketService, ExchangeClientRegistry clients, RiskGuard riskGuard, TransactionTemplate tx) {
		this.orderRepository = orderRepository;
		this.accountService = accountService;
		this.marketService = marketService;
		this.clients = clients;
		this.riskGuard = riskGuard;
		this.tx = tx;
	}

	public PlaceOrderResult place(ExchangeAccount account, PlaceOrderCommand cmd) {
		if (account.getEnvironment() == ExchangeAccount.Environment.PAPER) {
			// TODO(Phase 3): PaperExchangeClient(시뮬레이터)
			throw new BusinessException(ErrorCode.INVALID_STATE, "PAPER 계정 주문은 아직 지원하지 않습니다");
		}
		FuturesSymbol spec = marketService.getSymbol(account.getExchange(), cmd.symbol());
		ExPlaceOrderRequest req = normalizeAndValidate(account, spec, cmd);

		boolean hasStopLoss = cmd.stopLossPrice() != null;
		riskGuard.check(new RiskGuard.OrderContext(account, spec, req, null, cmd.source(), cmd.botId(), hasStopLoss));

		ApiCredential cred = accountService.credentialOf(account);
		ExchangeClient client = clients.get(account.getExchange());

		FuturesOrder main = submit(account, client, cred, req, cmd, null);

		// 주의: closePosition TP/SL 은 해당 심볼(포지션측)의 "전체 포지션"을 종료한다.
		// 지정가 진입이 미체결인 상태에서 기존 포지션이 있으면 그 포지션에 TP/SL 이 걸린다.
		// TODO(Phase 1): 지정가 진입은 체결(ORDER_TRADE_UPDATE) 수신 후 TP/SL 등록으로 변경
		List<FuturesOrder> linked = new ArrayList<>();
		if (main.getStatus() != OrderStatus.REJECTED && (cmd.takeProfitPrice() != null || cmd.stopLossPrice() != null)) {
			OrderSide exitSide = req.side() == OrderSide.BUY ? OrderSide.SELL : OrderSide.BUY;
			if (cmd.takeProfitPrice() != null) {
				linked.add(submit(account, client, cred, exitOrder(spec, req, exitSide, OrderType.TAKE_PROFIT_MARKET,
						cmd.takeProfitPrice(), account), cmd, main.getId()));
			}
			if (cmd.stopLossPrice() != null) {
				linked.add(submit(account, client, cred, exitOrder(spec, req, exitSide, OrderType.STOP_MARKET,
						cmd.stopLossPrice(), account), cmd, main.getId()));
			}
		}
		return new PlaceOrderResult(main, linked, req.price(), req.quantity());
	}

	public FuturesOrder cancel(Long orderId) {
		FuturesOrder order = orderRepository.findById(orderId)
				.orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND, "주문을 찾을 수 없습니다"));
		ExchangeAccount account = accountService.get(order.getAccountId());
		if (!order.getStatus().isOpen()) {
			throw new BusinessException(ErrorCode.INVALID_STATE, "취소할 수 없는 주문 상태입니다: " + order.getStatus());
		}
		ExOrder ex = clients.get(account.getExchange())
				.cancelOrder(accountService.credentialOf(account), order.getSymbol(), order.getClientOrderId());
		return tx.execute(s -> {
			FuturesOrder fresh = orderRepository.findById(orderId).orElseThrow();
			fresh.applyExchange(ex);
			return fresh;
		});
	}

	public List<FuturesOrder> openOrders(ExchangeAccount account, String symbol) {
		return orderRepository.findByAccountIdAndStatusInOrderByIdDesc(account.getId(), OPEN).stream()
				.filter(o -> symbol == null || symbol.equalsIgnoreCase(o.getSymbol()))
				.toList();
	}

	// ---------------------------------------------------------------------

	private FuturesOrder submit(ExchangeAccount account, ExchangeClient client, ApiCredential cred,
			ExPlaceOrderRequest req, PlaceOrderCommand cmd, Long parentId) {
		FuturesOrder saved = tx.execute(s -> orderRepository
				.save(FuturesOrder.pending(account.getId(), req, cmd.source(), cmd.botId(), parentId)));
		Long id = saved.getId();
		ExOrder result = null;
		String rejectReason = null;
		boolean unknown = false;
		try {
			result = client.placeOrder(cred, req);
		}
		catch (ExchangeException e) {
			if (e.isRejected()) {
				rejectReason = e.getMessage();
			}
			else {
				// 타임아웃/네트워크 오류: 거래소 처리 여부 불명 → 재전송 금지, 조회로 확정
				unknown = true;
				log.warn("주문 전송 결과 불명 clientOrderId={} : {}", req.clientOrderId(), e.getMessage());
				result = tryQuery(client, cred, req);
			}
		}
		final ExOrder finalResult = result;
		final String finalReject = rejectReason;
		final boolean stillUnknown = unknown && result == null;
		return tx.execute(s -> {
			FuturesOrder o = orderRepository.findById(id).orElseThrow();
			o.markSubmitted();
			if (finalResult != null) {
				o.applyExchange(finalResult);
			}
			else if (finalReject != null) {
				o.reject(finalReject);
			}
			else if (stillUnknown) {
				o.markUnknown(); // TODO: OpenOrderReconcileJob 이 확정
			}
			return o;
		});
	}

	private ExOrder tryQuery(ExchangeClient client, ApiCredential cred, ExPlaceOrderRequest req) {
		try {
			return client.queryOrder(cred, req.symbol(), req.clientOrderId());
		}
		catch (ExchangeException e) {
			log.warn("주문 조회 실패 clientOrderId={} : {}", req.clientOrderId(), e.getMessage());
			return null;
		}
	}

	private ExPlaceOrderRequest normalizeAndValidate(ExchangeAccount account, FuturesSymbol spec,
			PlaceOrderCommand cmd) {
		OrderType type = cmd.type();
		boolean needsPrice = type == OrderType.LIMIT || type == OrderType.STOP || type == OrderType.TAKE_PROFIT;
		boolean needsStop = type == OrderType.STOP || type == OrderType.STOP_MARKET || type == OrderType.TAKE_PROFIT
				|| type == OrderType.TAKE_PROFIT_MARKET;
		boolean market = type == OrderType.MARKET || type == OrderType.STOP_MARKET
				|| type == OrderType.TAKE_PROFIT_MARKET || type == OrderType.TRAILING_STOP_MARKET;

		if (needsPrice && (cmd.price() == null || cmd.price().signum() <= 0)) {
			throw new BusinessException(ErrorCode.VALIDATION_FAILED, "가격을 입력해주세요");
		}
		if (needsStop && (cmd.stopPrice() == null || cmd.stopPrice().signum() <= 0)) {
			throw new BusinessException(ErrorCode.VALIDATION_FAILED, "트리거 가격을 입력해주세요");
		}
		if (type == OrderType.TRAILING_STOP_MARKET && cmd.callbackRate() == null) {
			throw new BusinessException(ErrorCode.VALIDATION_FAILED, "콜백 비율을 입력해주세요");
		}

		PositionSide positionSide = resolvePositionSide(account, cmd);
		BigDecimal price = needsPrice ? spec.normalizePrice(cmd.price()) : null;
		BigDecimal stopPrice = needsStop ? spec.normalizePrice(cmd.stopPrice()) : null;
		BigDecimal qty = spec.normalizeQty(cmd.quantity(), market);

		if (qty == null || qty.compareTo(spec.getMinQty()) < 0) {
			throw new BusinessException(ErrorCode.INVALID_STEP_SIZE,
					"최소 주문 수량은 " + spec.getMinQty().stripTrailingZeros().toPlainString() + " 입니다",
					Map.of("minQty", spec.getMinQty().toPlainString(), "stepSize", spec.getStepSize().toPlainString()));
		}
		if (price != null && !cmd.reduceOnly() && price.multiply(qty).compareTo(spec.getMinNotional()) < 0) {
			throw new BusinessException(ErrorCode.MIN_NOTIONAL,
					"최소 주문 금액은 " + spec.getMinNotional().stripTrailingZeros().toPlainString() + " USDT 입니다",
					Map.of("minNotional", spec.getMinNotional().toPlainString()));
		}
		validateExitPrices(cmd, price);

		TimeInForce tif = needsPrice ? (cmd.timeInForce() != null ? cmd.timeInForce() : TimeInForce.GTC) : null;
		WorkingType working = needsStop ? (cmd.workingType() != null ? cmd.workingType() : WorkingType.MARK_PRICE)
				: null;
		return new ExPlaceOrderRequest(spec.getSymbol(), newClientOrderId(account.getId()), cmd.side(), positionSide,
				type, tif, price, stopPrice, working, qty, cmd.reduceOnly(), false, cmd.callbackRate());
	}

	private static PositionSide resolvePositionSide(ExchangeAccount account, PlaceOrderCommand cmd) {
		boolean hedge = account.getPositionMode() == com.trading.view.common.type.PositionMode.HEDGE;
		if (!hedge) {
			return PositionSide.BOTH;
		}
		if (cmd.positionSide() == null || cmd.positionSide() == PositionSide.BOTH) {
			throw new BusinessException(ErrorCode.VALIDATION_FAILED, "Hedge 모드에서는 LONG/SHORT 를 지정해야 합니다");
		}
		return cmd.positionSide();
	}

	/** LONG 진입: SL < 진입가 < TP, SHORT 진입: TP < 진입가 < SL (시장가는 진입가 미정이므로 SL/TP 대소만 검사) */
	private static void validateExitPrices(PlaceOrderCommand cmd, BigDecimal entry) {
		BigDecimal tp = cmd.takeProfitPrice();
		BigDecimal sl = cmd.stopLossPrice();
		boolean longEntry = cmd.side() == OrderSide.BUY;
		if (tp != null && sl != null && (longEntry ? tp.compareTo(sl) <= 0 : tp.compareTo(sl) >= 0)) {
			throw new BusinessException(ErrorCode.VALIDATION_FAILED, "익절가/손절가 방향이 올바르지 않습니다");
		}
		if (entry == null) {
			return;
		}
		if (tp != null && (longEntry ? tp.compareTo(entry) <= 0 : tp.compareTo(entry) >= 0)) {
			throw new BusinessException(ErrorCode.VALIDATION_FAILED, "익절가가 진입가 기준 방향과 맞지 않습니다");
		}
		if (sl != null && (longEntry ? sl.compareTo(entry) >= 0 : sl.compareTo(entry) <= 0)) {
			throw new BusinessException(ErrorCode.VALIDATION_FAILED, "손절가가 진입가 기준 방향과 맞지 않습니다");
		}
	}

	private ExPlaceOrderRequest exitOrder(FuturesSymbol spec, ExPlaceOrderRequest entry, OrderSide exitSide,
			OrderType type, BigDecimal trigger, ExchangeAccount account) {
		return new ExPlaceOrderRequest(spec.getSymbol(), newClientOrderId(account.getId()), exitSide,
				entry.positionSide(), type, null, null, spec.normalizePrice(trigger), WorkingType.MARK_PRICE, null,
				false, true, null);
	}

	/** tv-{accountId}-{base36 time}{random}, 최대 36자 (Binance newClientOrderId 제한) */
	private String newClientOrderId(Long accountId) {
		StringBuilder sb = new StringBuilder("tv-").append(accountId).append('-')
				.append(Long.toString(System.currentTimeMillis(), 36));
		while (sb.length() < 32) {
			sb.append(ID_CHARS[random.nextInt(ID_CHARS.length)]);
		}
		return sb.substring(0, Math.min(sb.length(), 36));
	}

	public record PlaceOrderResult(FuturesOrder order, List<FuturesOrder> linkedOrders, BigDecimal normalizedPrice,
			BigDecimal normalizedQuantity) {
	}
}

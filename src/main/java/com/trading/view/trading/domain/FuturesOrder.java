package com.trading.view.trading.domain;

import java.math.BigDecimal;
import java.time.Instant;

import com.trading.view.common.entity.BaseTimeEntity;
import com.trading.view.common.type.OrderSide;
import com.trading.view.common.type.OrderSource;
import com.trading.view.common.type.OrderStatus;
import com.trading.view.common.type.OrderType;
import com.trading.view.common.type.PositionSide;
import com.trading.view.common.type.TimeInForce;
import com.trading.view.common.type.WorkingType;
import com.trading.view.exchange.dto.ExOrder;
import com.trading.view.exchange.dto.ExPlaceOrderRequest;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;

@Entity
@Table(name = "futures_order")
public class FuturesOrder extends BaseTimeEntity {

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	@Column(name = "account_id", nullable = false)
	private Long accountId;

	@Column(nullable = false, length = 30)
	private String symbol;

	@Column(name = "client_order_id", nullable = false, length = 36)
	private String clientOrderId;

	@Column(name = "exchange_order_id", length = 40)
	private String exchangeOrderId;

	@Column(name = "parent_order_id")
	private Long parentOrderId;

	@Enumerated(EnumType.STRING)
	@Column(nullable = false, length = 4)
	private OrderSide side;

	@Enumerated(EnumType.STRING)
	@Column(name = "position_side", nullable = false, length = 5)
	private PositionSide positionSide;

	@Enumerated(EnumType.STRING)
	@Column(name = "order_type", nullable = false, length = 30)
	private OrderType orderType;

	@Enumerated(EnumType.STRING)
	@Column(name = "time_in_force", length = 5)
	private TimeInForce timeInForce;

	@Column(precision = 36, scale = 18)
	private BigDecimal price;

	@Column(name = "stop_price", precision = 36, scale = 18)
	private BigDecimal stopPrice;

	@Enumerated(EnumType.STRING)
	@Column(name = "working_type", length = 15)
	private WorkingType workingType;

	@Column(name = "callback_rate", precision = 6, scale = 3)
	private BigDecimal callbackRate;

	@Column(precision = 36, scale = 18)
	private BigDecimal quantity;

	@Column(name = "executed_qty", nullable = false, precision = 36, scale = 18)
	private BigDecimal executedQty = BigDecimal.ZERO;

	@Column(name = "avg_price", precision = 36, scale = 18)
	private BigDecimal avgPrice;

	@Column(name = "cum_quote", nullable = false, precision = 36, scale = 18)
	private BigDecimal cumQuote = BigDecimal.ZERO;

	@Column(name = "reduce_only", nullable = false)
	private boolean reduceOnly;

	@Column(name = "close_position", nullable = false)
	private boolean closePosition;

	@Enumerated(EnumType.STRING)
	@Column(nullable = false, length = 20)
	private OrderStatus status;

	@Column(name = "reject_reason", length = 500)
	private String rejectReason;

	@Enumerated(EnumType.STRING)
	@Column(nullable = false, length = 10)
	private OrderSource source;

	@Column(name = "bot_id")
	private Long botId;

	@Column(name = "leverage_at_order")
	private Integer leverageAtOrder;

	@Column(name = "submitted_at")
	private Instant submittedAt;

	@Column(name = "exchange_updated_at")
	private Instant exchangeUpdatedAt;

	@Version
	@Column(nullable = false)
	private long version;

	protected FuturesOrder() {
	}

	public static FuturesOrder pending(Long accountId, ExPlaceOrderRequest req, OrderSource source, Long botId,
			Long parentOrderId) {
		FuturesOrder o = new FuturesOrder();
		o.accountId = accountId;
		o.symbol = req.symbol();
		o.clientOrderId = req.clientOrderId();
		o.parentOrderId = parentOrderId;
		o.side = req.side();
		o.positionSide = req.positionSide();
		o.orderType = req.type();
		o.timeInForce = req.timeInForce();
		o.price = req.price();
		o.stopPrice = req.stopPrice();
		o.workingType = req.workingType();
		o.callbackRate = req.callbackRate();
		o.quantity = req.closePosition() ? null : req.quantity();
		o.reduceOnly = req.reduceOnly();
		o.closePosition = req.closePosition();
		o.status = OrderStatus.PENDING_SUBMIT;
		o.source = source;
		o.botId = botId;
		return o;
	}

	public void markSubmitted() {
		this.submittedAt = Instant.now();
	}

	/** 거래소 응답/이벤트 반영. 더 오래된 이벤트는 무시(순서 역전 방지) */
	public boolean applyExchange(ExOrder ex) {
		if (ex.updateTime() != null && exchangeUpdatedAt != null && ex.updateTime().isBefore(exchangeUpdatedAt)) {
			return false;
		}
		this.exchangeOrderId = ex.exchangeOrderId();
		this.status = ex.status();
		this.executedQty = ex.executedQty();
		this.avgPrice = ex.avgPrice() != null && ex.avgPrice().signum() > 0 ? ex.avgPrice() : this.avgPrice;
		this.cumQuote = ex.cumQuote();
		this.exchangeUpdatedAt = ex.updateTime();
		return true;
	}

	public void reject(String reason) {
		this.status = OrderStatus.REJECTED;
		this.rejectReason = reason != null && reason.length() > 500 ? reason.substring(0, 500) : reason;
	}

	public void markUnknown() {
		this.status = OrderStatus.UNKNOWN;
	}

	public Long getId() {
		return id;
	}

	public Long getAccountId() {
		return accountId;
	}

	public String getSymbol() {
		return symbol;
	}

	public String getClientOrderId() {
		return clientOrderId;
	}

	public String getExchangeOrderId() {
		return exchangeOrderId;
	}

	public Long getParentOrderId() {
		return parentOrderId;
	}

	public OrderSide getSide() {
		return side;
	}

	public PositionSide getPositionSide() {
		return positionSide;
	}

	public OrderType getOrderType() {
		return orderType;
	}

	public TimeInForce getTimeInForce() {
		return timeInForce;
	}

	public BigDecimal getPrice() {
		return price;
	}

	public BigDecimal getStopPrice() {
		return stopPrice;
	}

	public BigDecimal getQuantity() {
		return quantity;
	}

	public BigDecimal getExecutedQty() {
		return executedQty;
	}

	public BigDecimal getAvgPrice() {
		return avgPrice;
	}

	public boolean isReduceOnly() {
		return reduceOnly;
	}

	public boolean isClosePosition() {
		return closePosition;
	}

	public OrderStatus getStatus() {
		return status;
	}

	public String getRejectReason() {
		return rejectReason;
	}

	public OrderSource getSource() {
		return source;
	}
}

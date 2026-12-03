package com.trading.view.market.domain;

import java.io.Serializable;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.Objects;

import com.trading.view.exchange.ExchangeType;
import com.trading.view.exchange.dto.ExSymbol;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.Table;

/** 선물 계약 스펙 (table: symbol) */
@Entity
@Table(name = "symbol")
@IdClass(FuturesSymbol.Key.class)
public class FuturesSymbol {

	@Id
	@Enumerated(EnumType.STRING)
	@Column(length = 30)
	private ExchangeType exchange;

	@Id
	@Column(length = 30)
	private String symbol;

	@Column(name = "base_asset", nullable = false, length = 15)
	private String baseAsset;

	@Column(name = "quote_asset", nullable = false, length = 10)
	private String quoteAsset;

	@Column(name = "margin_asset", nullable = false, length = 10)
	private String marginAsset;

	/** 거래소 원문 (PERPETUAL, CURRENT_QUARTER, TRADIFI_PERPETUAL ...) — V2 에서 CHECK 제거 */
	@Column(name = "contract_type", nullable = false, length = 30)
	private String contractType;

	@Column(name = "delivery_date")
	private Instant deliveryDate;

	@Column(nullable = false, length = 20)
	private String status;

	@Column(name = "tick_size", nullable = false, precision = 36, scale = 18)
	private BigDecimal tickSize;

	@Column(name = "step_size", nullable = false, precision = 36, scale = 18)
	private BigDecimal stepSize;

	@Column(name = "min_qty", nullable = false, precision = 36, scale = 18)
	private BigDecimal minQty;

	@Column(name = "max_qty", nullable = false, precision = 36, scale = 18)
	private BigDecimal maxQty;

	@Column(name = "market_step_size", nullable = false, precision = 36, scale = 18)
	private BigDecimal marketStepSize;

	@Column(name = "market_max_qty", nullable = false, precision = 36, scale = 18)
	private BigDecimal marketMaxQty;

	@Column(name = "min_notional", nullable = false, precision = 36, scale = 18)
	private BigDecimal minNotional;

	@Column(name = "price_precision", nullable = false)
	private short pricePrecision;

	@Column(name = "qty_precision", nullable = false)
	private short qtyPrecision;

	@Column(name = "max_leverage", nullable = false)
	private int maxLeverage;

	@Column(name = "maker_fee_rate", nullable = false, precision = 10, scale = 6)
	private BigDecimal makerFeeRate = new BigDecimal("0.0002");

	@Column(name = "taker_fee_rate", nullable = false, precision = 10, scale = 6)
	private BigDecimal takerFeeRate = new BigDecimal("0.0005");

	@Column(name = "price_up_pct", precision = 10, scale = 6)
	private BigDecimal priceUpPct;

	@Column(name = "price_down_pct", precision = 10, scale = 6)
	private BigDecimal priceDownPct;

	@Column(name = "onboard_date")
	private Instant onboardDate;

	@Column(name = "synced_at", nullable = false)
	private Instant syncedAt;

	protected FuturesSymbol() {
	}

	public FuturesSymbol(ExchangeType exchange, String symbol) {
		this.exchange = exchange;
		this.symbol = symbol;
		this.maxLeverage = 20; // 레버리지 브래킷 동기화 전 기본값 (TODO: leverageBracket 동기화)
	}

	public void apply(ExSymbol s) {
		this.baseAsset = s.baseAsset();
		this.quoteAsset = s.quoteAsset();
		this.marginAsset = s.marginAsset();
		this.contractType = s.contractType();
		this.deliveryDate = s.deliveryDate() != null && s.deliveryDate().getEpochSecond() < 4_000_000_000L
				? s.deliveryDate() : null; // 무기한 계약은 2100년대 값이 내려옴
		this.status = s.status();
		this.tickSize = s.tickSize();
		this.stepSize = s.stepSize();
		this.minQty = s.minQty();
		this.maxQty = s.maxQty();
		this.marketStepSize = s.marketStepSize();
		this.marketMaxQty = s.marketMaxQty();
		this.minNotional = s.minNotional();
		this.pricePrecision = (short) s.pricePrecision();
		this.qtyPrecision = (short) s.qtyPrecision();
		this.priceUpPct = s.priceUpPct();
		this.priceDownPct = s.priceDownPct();
		this.onboardDate = s.onboardDate();
		this.syncedAt = Instant.now();
	}

	public boolean isTrading() {
		return "TRADING".equals(status);
	}

	/** 가격을 tickSize 배수로 내림 */
	public BigDecimal normalizePrice(BigDecimal price) {
		return floorToStep(price, tickSize);
	}

	/** 수량을 stepSize 배수로 내림 (시장가는 marketStepSize) */
	public BigDecimal normalizeQty(BigDecimal qty, boolean market) {
		return floorToStep(qty, market ? marketStepSize : stepSize);
	}

	private static BigDecimal floorToStep(BigDecimal value, BigDecimal step) {
		if (value == null || step == null || step.signum() == 0) {
			return value;
		}
		return value.divide(step, 0, RoundingMode.DOWN).multiply(step).stripTrailingZeros();
	}

	public ExchangeType getExchange() {
		return exchange;
	}

	public String getSymbol() {
		return symbol;
	}

	public String getBaseAsset() {
		return baseAsset;
	}

	public String getQuoteAsset() {
		return quoteAsset;
	}

	public String getContractType() {
		return contractType;
	}

	public String getStatus() {
		return status;
	}

	public BigDecimal getTickSize() {
		return tickSize;
	}

	public BigDecimal getStepSize() {
		return stepSize;
	}

	public BigDecimal getMinQty() {
		return minQty;
	}

	public BigDecimal getMinNotional() {
		return minNotional;
	}

	public int getPricePrecision() {
		return pricePrecision;
	}

	public int getQtyPrecision() {
		return qtyPrecision;
	}

	public int getMaxLeverage() {
		return maxLeverage;
	}

	public BigDecimal getMakerFeeRate() {
		return makerFeeRate;
	}

	public BigDecimal getTakerFeeRate() {
		return takerFeeRate;
	}

	public static class Key implements Serializable {
		private ExchangeType exchange;
		private String symbol;

		public Key() {
		}

		public Key(ExchangeType exchange, String symbol) {
			this.exchange = exchange;
			this.symbol = symbol;
		}

		@Override
		public boolean equals(Object o) {
			return o instanceof Key k && exchange == k.exchange && Objects.equals(symbol, k.symbol);
		}

		@Override
		public int hashCode() {
			return Objects.hash(exchange, symbol);
		}
	}
}

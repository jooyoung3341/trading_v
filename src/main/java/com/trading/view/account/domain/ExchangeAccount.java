package com.trading.view.account.domain;

import java.math.BigDecimal;
import java.time.Instant;

import com.trading.view.common.entity.BaseTimeEntity;
import com.trading.view.common.type.PositionMode;
import com.trading.view.exchange.ExchangeType;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

@Entity
@Table(name = "exchange_account")
public class ExchangeAccount extends BaseTimeEntity {

	public enum Environment {
		MAINNET, TESTNET, PAPER
	}

	public enum Status {
		ACTIVE, INVALID, DISABLED, DELETED
	}

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	@Column(nullable = false, length = 50)
	private String alias;

	@Enumerated(EnumType.STRING)
	@Column(nullable = false, length = 30)
	private ExchangeType exchange;

	@Enumerated(EnumType.STRING)
	@Column(nullable = false, length = 10)
	private Environment environment;

	@Column(name = "api_key_enc", length = 512)
	private String apiKeyEnc;

	@Column(name = "api_secret_enc", length = 512)
	private String apiSecretEnc;

	@Column(name = "api_key_masked", length = 20)
	private String apiKeyMasked;

	@Column(name = "key_version", nullable = false)
	private int keyVersion = 1;

	@Column(length = 100)
	private String permissions;

	@Enumerated(EnumType.STRING)
	@Column(name = "position_mode", nullable = false, length = 10)
	private PositionMode positionMode = PositionMode.ONE_WAY;

	@Column(name = "multi_assets_margin", nullable = false)
	private boolean multiAssetsMargin;

	@Column(name = "paper_initial_balance", precision = 36, scale = 18)
	private BigDecimal paperInitialBalance;

	@Enumerated(EnumType.STRING)
	@Column(nullable = false, length = 20)
	private Status status = Status.ACTIVE;

	@Column(name = "status_message")
	private String statusMessage;

	@Column(name = "last_synced_at")
	private Instant lastSyncedAt;

	protected ExchangeAccount() {
	}

	public static ExchangeAccount live(String alias, ExchangeType exchange, Environment env, String apiKeyEnc,
			String apiSecretEnc, String apiKeyMasked) {
		if (env == Environment.PAPER) {
			throw new IllegalArgumentException("PAPER 계정은 paper() 로 생성");
		}
		ExchangeAccount a = new ExchangeAccount();
		a.alias = alias;
		a.exchange = exchange;
		a.environment = env;
		a.apiKeyEnc = apiKeyEnc;
		a.apiSecretEnc = apiSecretEnc;
		a.apiKeyMasked = apiKeyMasked;
		a.permissions = "READ,FUTURES";
		return a;
	}

	public static ExchangeAccount paper(String alias, ExchangeType exchange, BigDecimal initialBalance) {
		ExchangeAccount a = new ExchangeAccount();
		a.alias = alias;
		a.exchange = exchange;
		a.environment = Environment.PAPER;
		a.paperInitialBalance = initialBalance;
		return a;
	}

	public boolean isTradable() {
		return status == Status.ACTIVE;
	}

	public void markSynced() {
		this.lastSyncedAt = Instant.now();
		if (status == Status.INVALID) {
			this.status = Status.ACTIVE;
			this.statusMessage = null;
		}
	}

	public void markInvalid(String message) {
		this.status = Status.INVALID;
		this.statusMessage = message != null && message.length() > 255 ? message.substring(0, 255) : message;
	}

	public void delete() {
		this.status = Status.DELETED;
		this.apiKeyEnc = null;
		this.apiSecretEnc = null;
	}

	public Long getId() {
		return id;
	}

	public String getAlias() {
		return alias;
	}

	public ExchangeType getExchange() {
		return exchange;
	}

	public Environment getEnvironment() {
		return environment;
	}

	public String getApiKeyEnc() {
		return apiKeyEnc;
	}

	public String getApiSecretEnc() {
		return apiSecretEnc;
	}

	public String getApiKeyMasked() {
		return apiKeyMasked;
	}

	public String getPermissions() {
		return permissions;
	}

	public PositionMode getPositionMode() {
		return positionMode;
	}

	public Status getStatus() {
		return status;
	}

	public String getStatusMessage() {
		return statusMessage;
	}

	public Instant getLastSyncedAt() {
		return lastSyncedAt;
	}
}

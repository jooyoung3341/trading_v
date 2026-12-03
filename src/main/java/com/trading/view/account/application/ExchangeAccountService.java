package com.trading.view.account.application;

import java.math.BigDecimal;
import java.util.List;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.trading.view.account.domain.ExchangeAccount;
import com.trading.view.account.repository.ExchangeAccountRepository;
import com.trading.view.common.crypto.AesGcmEncryptor;
import com.trading.view.common.error.BusinessException;
import com.trading.view.common.error.ErrorCode;
import com.trading.view.exchange.ExchangeClientRegistry;
import com.trading.view.exchange.ExchangeException;
import com.trading.view.exchange.ExchangeType;
import com.trading.view.exchange.dto.ApiCredential;
import com.trading.view.exchange.dto.ExBalance;

/**
 * SCR-ACC-001 거래소 계정 관리.
 * TODO(Phase 1): 출금 권한 키 거절(API_KEY_WITHDRAW_ENABLED) – Binance /sapi/v1/account/apiRestrictions 조회
 */
@Service
public class ExchangeAccountService {

	private final ExchangeAccountRepository accountRepository;
	private final AesGcmEncryptor encryptor;
	private final ExchangeClientRegistry clients;
	private final boolean allowMainnet;

	public ExchangeAccountService(ExchangeAccountRepository accountRepository, AesGcmEncryptor encryptor,
			ExchangeClientRegistry clients, @Value("${tv.exchange.allow-mainnet:true}") boolean allowMainnet) {
		this.accountRepository = accountRepository;
		this.encryptor = encryptor;
		this.clients = clients;
		this.allowMainnet = allowMainnet;
	}

	/** 실제 거래소 계정 목록 (봇 전용 내부 PAPER 계정은 제외) */
	@Transactional(readOnly = true)
	public List<ExchangeAccount> list() {
		return accountRepository.findByStatusNotOrderByIdAsc(ExchangeAccount.Status.DELETED).stream()
				.filter(a -> a.getEnvironment() != ExchangeAccount.Environment.PAPER)
				.toList();
	}

	@Transactional(readOnly = true)
	public ExchangeAccount get(Long accountId) {
		return accountRepository.findById(accountId)
				.filter(a -> a.getStatus() != ExchangeAccount.Status.DELETED)
				.orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND, "거래소 계정을 찾을 수 없습니다"));
	}

	public ApiCredential credentialOf(ExchangeAccount account) {
		if (account.getEnvironment() == ExchangeAccount.Environment.PAPER) {
			throw new BusinessException(ErrorCode.INVALID_STATE, "PAPER 계정은 거래소 자격증명이 없습니다");
		}
		return new ApiCredential(encryptor.decrypt(account.getApiKeyEnc()), encryptor.decrypt(account.getApiSecretEnc()),
				account.getEnvironment() == ExchangeAccount.Environment.TESTNET);
	}

	@Transactional
	public ExchangeAccount register(RegisterAccountCommand cmd) {
		if (accountRepository.existsByAliasAndStatusNot(cmd.alias(), ExchangeAccount.Status.DELETED)) {
			throw new BusinessException(ErrorCode.DUPLICATE, "이미 사용 중인 별칭입니다");
		}
		if (cmd.environment() == ExchangeAccount.Environment.PAPER) {
			if (cmd.paperInitialBalance() == null || cmd.paperInitialBalance().signum() <= 0) {
				throw new BusinessException(ErrorCode.VALIDATION_FAILED, "PAPER 계정 초기 자본을 입력해주세요");
			}
			return accountRepository.save(ExchangeAccount.paper(cmd.alias(), cmd.exchange(), cmd.paperInitialBalance()));
		}
		if (cmd.environment() == ExchangeAccount.Environment.MAINNET && !allowMainnet) {
			throw new BusinessException(ErrorCode.MAINNET_NOT_ALLOWED);
		}
		if (isBlank(cmd.apiKey()) || isBlank(cmd.apiSecret())) {
			throw new BusinessException(ErrorCode.VALIDATION_FAILED, "API Key/Secret 을 입력해주세요");
		}

		// 키 유효성: 잔고 조회가 성공해야 등록
		ApiCredential cred = new ApiCredential(cmd.apiKey().trim(), cmd.apiSecret().trim(),
				cmd.environment() == ExchangeAccount.Environment.TESTNET);
		try {
			clients.get(cmd.exchange()).fetchBalance(cred);
		}
		catch (ExchangeException e) {
			if (e.isRejected()) {
				throw new BusinessException(ErrorCode.API_KEY_INVALID, "API 키 검증 실패: " + e.getMessage());
			}
			throw e;
		}

		ExchangeAccount account = ExchangeAccount.live(cmd.alias(), cmd.exchange(), cmd.environment(),
				encryptor.encrypt(cred.apiKey()), encryptor.encrypt(cred.apiSecret()), ApiCredential.mask(cred.apiKey()));
		account.markSynced();
		return accountRepository.save(account);
	}

	@Transactional
	public ConnectionTestResult test(Long accountId) {
		ExchangeAccount account = get(accountId);
		long start = System.nanoTime();
		try {
			ExBalance balance = clients.get(account.getExchange()).fetchBalance(credentialOf(account));
			account.markSynced();
			return new ConnectionTestResult(true, (System.nanoTime() - start) / 1_000_000, balance, null);
		}
		catch (ExchangeException e) {
			if (e.isRejected()) {
				account.markInvalid(e.getMessage());
			}
			return new ConnectionTestResult(false, (System.nanoTime() - start) / 1_000_000, null, e.getMessage());
		}
	}

	@Transactional
	public void delete(Long accountId) {
		// TODO(Phase 3): RUNNING 봇이 있으면 INVALID_STATE
		get(accountId).delete();
	}

	private static boolean isBlank(String s) {
		return s == null || s.isBlank();
	}

	public record RegisterAccountCommand(String alias, ExchangeType exchange, ExchangeAccount.Environment environment,
			String apiKey, String apiSecret, BigDecimal paperInitialBalance) {
	}

	public record ConnectionTestResult(boolean ok, long latencyMs, ExBalance balance, String error) {
	}
}

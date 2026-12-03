package com.trading.view.market.application;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import com.trading.view.exchange.ExchangeType;

/**
 * 기동 시 + 매일 00:05 UTC 계약 스펙 동기화.
 * TODO(다중 인스턴스): ShedLock 으로 중복 실행 방지
 */
@Component
public class SymbolSyncJob {

	private static final Logger log = LoggerFactory.getLogger(SymbolSyncJob.class);

	private final MarketService marketService;
	private final boolean syncOnStartup;
	private final ExchangeType defaultExchange;

	public SymbolSyncJob(MarketService marketService,
			@Value("${tv.market.sync-symbols-on-startup:true}") boolean syncOnStartup,
			@Value("${tv.market.default-exchange:BINANCE_FUTURES}") ExchangeType defaultExchange) {
		this.marketService = marketService;
		this.syncOnStartup = syncOnStartup;
		this.defaultExchange = defaultExchange;
	}

	@EventListener(ApplicationReadyEvent.class)
	public void onStartup() {
		if (syncOnStartup) {
			run();
		}
	}

	@Scheduled(cron = "0 5 0 * * *", zone = "UTC")
	public void run() {
		try {
			marketService.syncSymbols(defaultExchange);
		}
		catch (Exception e) {
			log.warn("심볼 동기화 실패 (다음 주기에 재시도): {}", e.getMessage());
		}
	}
}

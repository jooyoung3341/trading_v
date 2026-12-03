package com.trading.view.market.repository;

import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;

import com.trading.view.exchange.ExchangeType;
import com.trading.view.market.domain.FuturesSymbol;

public interface FuturesSymbolRepository extends JpaRepository<FuturesSymbol, FuturesSymbol.Key> {

	List<FuturesSymbol> findByExchangeAndStatusOrderBySymbolAsc(ExchangeType exchange, String status);
}

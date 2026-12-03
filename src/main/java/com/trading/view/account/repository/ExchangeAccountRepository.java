package com.trading.view.account.repository;

import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;

import com.trading.view.account.domain.ExchangeAccount;

public interface ExchangeAccountRepository extends JpaRepository<ExchangeAccount, Long> {

	List<ExchangeAccount> findByStatusNotOrderByIdAsc(ExchangeAccount.Status status);

	boolean existsByAliasAndStatusNot(String alias, ExchangeAccount.Status status);
}

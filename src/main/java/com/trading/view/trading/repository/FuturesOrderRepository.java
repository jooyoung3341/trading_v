package com.trading.view.trading.repository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

import com.trading.view.common.type.OrderStatus;
import com.trading.view.trading.domain.FuturesOrder;

public interface FuturesOrderRepository extends JpaRepository<FuturesOrder, Long> {

	Optional<FuturesOrder> findByAccountIdAndClientOrderId(Long accountId, String clientOrderId);

	List<FuturesOrder> findByAccountIdAndStatusInOrderByIdDesc(Long accountId, Collection<OrderStatus> statuses);

	List<FuturesOrder> findByParentOrderId(Long parentOrderId);

	Page<FuturesOrder> findByAccountIdOrderByIdDesc(Long accountId, Pageable pageable);
}

package com.trading.view.exchange;

import java.util.EnumMap;
import java.util.List;
import java.util.Map;

import org.springframework.stereotype.Component;

@Component
public class ExchangeClientRegistry {

	private final Map<ExchangeType, ExchangeClient> clients = new EnumMap<>(ExchangeType.class);

	public ExchangeClientRegistry(List<ExchangeClient> clientList) {
		clientList.forEach(c -> clients.put(c.type(), c));
	}

	public ExchangeClient get(ExchangeType type) {
		ExchangeClient client = clients.get(type);
		if (client == null) {
			throw new IllegalArgumentException("지원하지 않는 거래소: " + type);
		}
		return client;
	}
}

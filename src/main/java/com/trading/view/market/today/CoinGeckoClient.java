package com.trading.view.market.today;

import java.net.http.HttpClient;
import java.time.Duration;
import java.util.List;
import java.util.Map;

import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

/**
 * CoinGecko 공개 API (키 없음, 분당 호출 제한이 낮으므로 호출부에서 길게 캐시할 것).
 * - /coins/markets : 원화 기준 시가총액·순위
 * - /global : 시장 전체 시가총액·도미넌스
 */
@Component
public class CoinGeckoClient {

	private static final ParameterizedTypeReference<List<Map<String, Object>>> LIST_OF_MAP = new ParameterizedTypeReference<>() {
	};
	private static final ParameterizedTypeReference<Map<String, Object>> MAP = new ParameterizedTypeReference<>() {
	};

	private final RestClient rest;

	public CoinGeckoClient() {
		HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
		JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(http);
		factory.setReadTimeout(Duration.ofSeconds(15));
		this.rest = RestClient.builder()
				.baseUrl("https://api.coingecko.com/api/v3")
				.requestFactory(factory)
				.defaultHeader("Accept", "application/json")
				.defaultHeader("User-Agent", "trading-v")
				.build();
	}

	/** 시가총액 내림차순 코인 목록 (vs_currency 기준 가격·시총) */
	public List<Map<String, Object>> markets(String vsCurrency, int perPage, int page) {
		return rest.get()
				.uri(u -> u.path("/coins/markets")
						.queryParam("vs_currency", vsCurrency)
						.queryParam("order", "market_cap_desc")
						.queryParam("per_page", perPage)
						.queryParam("page", page)
						.build())
				.retrieve()
				.body(LIST_OF_MAP);
	}

	/** 시장 전체 (data 객체) */
	@SuppressWarnings("unchecked")
	public Map<String, Object> global() {
		Map<String, Object> body = rest.get().uri("/global").retrieve().body(MAP);
		return body != null ? (Map<String, Object>) body.get("data") : Map.of();
	}
}

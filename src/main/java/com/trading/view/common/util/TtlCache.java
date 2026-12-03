package com.trading.view.common.util;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

/** 키별 만료시간을 갖는 간단한 메모리 캐시 (외부 API 호출 제한 보호용) */
public class TtlCache {

	private record Entry(Object value, long expiresAt) {
	}

	private final Map<String, Entry> store = new ConcurrentHashMap<>();

	@SuppressWarnings("unchecked")
	public <T> T get(String key, long ttlMs, Supplier<T> loader) {
		long now = System.currentTimeMillis();
		Entry e = store.get(key);
		if (e != null && e.expiresAt() > now) {
			return (T) e.value();
		}
		T value = loader.get();
		store.put(key, new Entry(value, now + ttlMs));
		if (store.size() > 2_000) {
			store.entrySet().removeIf(x -> x.getValue().expiresAt() <= now);
		}
		return value;
	}
}

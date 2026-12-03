package com.trading.view.autotrade;

import java.util.List;
import java.util.Map;

import org.springframework.stereotype.Component;

import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/** JSONB 컬럼 ↔ Map/List 변환 */
@Component
public class Json {

	private static final TypeReference<Map<String, Object>> MAP = new TypeReference<>() {
	};
	private static final TypeReference<List<Map<String, Object>>> LIST = new TypeReference<>() {
	};

	private final JsonMapper mapper;

	public Json(JsonMapper mapper) {
		this.mapper = mapper;
	}

	public String write(Object o) {
		return o == null ? null : mapper.writeValueAsString(o);
	}

	public Map<String, Object> map(String s) {
		return s == null || s.isBlank() ? null : mapper.readValue(s, MAP);
	}

	public List<Map<String, Object>> list(String s) {
		return s == null || s.isBlank() ? List.of() : mapper.readValue(s, LIST);
	}
}

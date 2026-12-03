package com.trading.view.common.config;

import java.math.BigDecimal;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import tools.jackson.core.JsonGenerator;
import tools.jackson.databind.SerializationContext;
import tools.jackson.databind.ValueSerializer;
import tools.jackson.databind.module.SimpleModule;

/**
 * 모든 BigDecimal 을 plain 문자열로 직렬화 ("97410.5", 지수표기 없음).
 * 브라우저 JS 의 부동소수 오차를 막기 위한 API 규약 (docs/design/05-api-spec.md §1)
 */
@Configuration
public class JacksonConfig {

	@Bean
	SimpleModule decimalAsStringModule() {
		SimpleModule module = new SimpleModule("tv-decimal-as-string");
		module.addSerializer(BigDecimal.class, new ValueSerializer<BigDecimal>() {
			@Override
			public void serialize(BigDecimal value, JsonGenerator gen, SerializationContext ctxt) {
				gen.writeString(value.stripTrailingZeros().toPlainString());
			}
		});
		return module;
	}
}

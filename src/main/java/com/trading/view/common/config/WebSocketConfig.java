package com.trading.view.common.config;

import org.springframework.context.annotation.Configuration;
import org.springframework.messaging.simp.config.MessageBrokerRegistry;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.web.socket.config.annotation.EnableWebSocketMessageBroker;
import org.springframework.web.socket.config.annotation.StompEndpointRegistry;
import org.springframework.web.socket.config.annotation.WebSocketMessageBrokerConfigurer;

/**
 * STOMP 브로커. 토픽 규약은 docs/design/05-api-spec.md §4
 * - kline 실시간: KlineStreamRelay (/topic/market.{SYMBOL}.kline.{interval})
 * TODO(Phase 1): ticker/depth/trade 토픽, UserDataStreamManager → /topic/orders|positions|balance (단일 사용자라 /user/queue 미사용)
 */
@Configuration
@EnableWebSocketMessageBroker
public class WebSocketConfig implements WebSocketMessageBrokerConfigurer {

	@Override
	public void registerStompEndpoints(StompEndpointRegistry registry) {
		registry.addEndpoint("/ws").setAllowedOriginPatterns("http://localhost:*", "http://127.0.0.1:*", "https://*");
	}

	@Override
	public void configureMessageBroker(MessageBrokerRegistry registry) {
		ThreadPoolTaskScheduler heartbeat = new ThreadPoolTaskScheduler();
		heartbeat.setPoolSize(1);
		heartbeat.setThreadNamePrefix("ws-heartbeat-");
		heartbeat.initialize();
		registry.enableSimpleBroker("/topic", "/queue")
				.setHeartbeatValue(new long[] { 10_000, 10_000 })
				.setTaskScheduler(heartbeat);
		registry.setApplicationDestinationPrefixes("/app");
		registry.setUserDestinationPrefix("/user");
	}
}

package com.trading.view.market.today;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.Test;

class TodayCoinServiceTest {

	@Test
	void binanceBaseAssetMapsToCoinGeckoSymbol() {
		assertThat(TodayCoinService.cgSymbol("BTC")).isEqualTo("BTC");
		assertThat(TodayCoinService.cgSymbol("1000PEPE")).isEqualTo("PEPE");
		assertThat(TodayCoinService.cgSymbol("1000000MOG")).isEqualTo("MOG");
		assertThat(TodayCoinService.cgSymbol("1MBABYDOGE")).isEqualTo("BABYDOGE");
		assertThat(TodayCoinService.cgSymbol("1INCH")).isEqualTo("1INCH"); // 배수 접두가 아닌 이름은 그대로
	}

	@Test
	void hotScoreIsPercentileAverage() {
		// A 는 모든 항목 최고, C 는 모든 항목 최저, B 는 중간
		TodayCoinService.Row a = new TodayCoinService.Row("A", 300, -9, 30, 20);
		TodayCoinService.Row b = new TodayCoinService.Row("B", 200, 5, 20, 10);
		TodayCoinService.Row c = new TodayCoinService.Row("C", 100, 1, 10, 5);
		TodayCoinService.score(List.of(a, b, c));
		assertThat(a.hot).isEqualTo(100); // 등락은 절대값 기준 (-9% 가 가장 큼)
		assertThat(b.hot).isEqualTo(50);
		assertThat(c.hot).isEqualTo(0);
	}
}

package com.trading.view.autotrade.engine;

import java.util.List;

import com.trading.view.exchange.dto.ExCandle;

/** 엔진용 캔들 배열 (double — 시뮬레이션 성능용. 금액 저장 시 BigDecimal 로 변환) */
public final class Bars {

	public final long[] time;   // openTime epoch ms
	public final double[] open, high, low, close, volume;
	public final int size;

	public Bars(long[] time, double[] open, double[] high, double[] low, double[] close, double[] volume) {
		this.time = time;
		this.open = open;
		this.high = high;
		this.low = low;
		this.close = close;
		this.volume = volume;
		this.size = time.length;
	}

	public static Bars of(List<ExCandle> candles) {
		int n = candles.size();
		long[] t = new long[n];
		double[] o = new double[n], h = new double[n], l = new double[n], c = new double[n], v = new double[n];
		for (int i = 0; i < n; i++) {
			ExCandle k = candles.get(i);
			t[i] = k.openTime();
			o[i] = k.open().doubleValue();
			h[i] = k.high().doubleValue();
			l[i] = k.low().doubleValue();
			c[i] = k.close().doubleValue();
			v[i] = k.volume().doubleValue();
		}
		return new Bars(t, o, h, l, c, v);
	}
}

package com.trading.view.autotrade.engine;

import java.util.Arrays;

/**
 * 기술적 지표 계산. 모든 결과는 입력과 같은 길이 배열, 계산 불가 구간(워밍업)은 NaN.
 * 계산식은 화면 지표(indicators.js)와 동일하다 — 차트에서 보는 값으로 백테스트/봇이 판단하도록.
 */
public final class Ta {

	private Ta() {
	}

	static double[] nan(int n) {
		double[] a = new double[n];
		Arrays.fill(a, Double.NaN);
		return a;
	}

	public static double[] sma(double[] s, int n) {
		double[] out = nan(s.length);
		double sum = 0;
		int run = 0;
		for (int i = 0; i < s.length; i++) {
			if (Double.isNaN(s[i])) { sum = 0; run = 0; continue; }
			sum += s[i];
			run++;
			if (run > n) { sum -= s[i - n]; run = n; }
			if (run == n) out[i] = sum / n;
		}
		return out;
	}

	/** SMA 로 시작값을 잡는 지수이동평균. alpha<=0 이면 2/(n+1) */
	public static double[] ema(double[] s, int n, double alpha) {
		double[] out = nan(s.length);
		double k = alpha > 0 ? alpha : 2.0 / (n + 1);
		double prev = Double.NaN, sum = 0;
		int run = 0;
		for (int i = 0; i < s.length; i++) {
			double v = s[i];
			if (Double.isNaN(v)) { prev = Double.NaN; sum = 0; run = 0; continue; }
			if (Double.isNaN(prev)) {
				sum += v;
				run++;
				if (run == n) { prev = sum / n; out[i] = prev; }
			} else {
				prev = v * k + prev * (1 - k);
				out[i] = prev;
			}
		}
		return out;
	}

	public static double[] ema(double[] s, int n) {
		return ema(s, n, 0);
	}

	/** Wilder 이동평균 (RSI, ATR) */
	public static double[] rma(double[] s, int n) {
		return ema(s, n, 1.0 / n);
	}

	public static double[] wma(double[] s, int n) {
		double[] out = nan(s.length);
		double den = n * (n + 1) / 2.0;
		outer:
		for (int i = n - 1; i < s.length; i++) {
			double num = 0;
			for (int k = 0; k < n; k++) {
				double v = s[i - k];
				if (Double.isNaN(v)) continue outer;
				num += v * (n - k);
			}
			out[i] = num / den;
		}
		return out;
	}

	public static double[] hma(double[] s, int n) {
		double[] half = wma(s, Math.max(1, n / 2));
		double[] full = wma(s, n);
		double[] raw = new double[s.length];
		for (int i = 0; i < s.length; i++) raw[i] = 2 * half[i] - full[i];
		return wma(raw, Math.max(1, (int) Math.floor(Math.sqrt(n))));
	}

	public static double[] stdev(double[] s, int n) {
		double[] out = nan(s.length);
		double sum = 0, sq = 0;
		for (int i = 0; i < s.length; i++) {
			sum += s[i];
			sq += s[i] * s[i];
			if (i >= n) { sum -= s[i - n]; sq -= s[i - n] * s[i - n]; }
			if (i >= n - 1) {
				double mean = sum / n;
				out[i] = Math.sqrt(Math.max(0, sq / n - mean * mean));
			}
		}
		return out;
	}

	public static double[] rsi(double[] c, int n) {
		double[] gain = nan(c.length), loss = nan(c.length);
		for (int i = 1; i < c.length; i++) {
			double ch = c[i] - c[i - 1];
			gain[i] = Math.max(ch, 0);
			loss[i] = Math.max(-ch, 0);
		}
		double[] ag = rma(gain, n), al = rma(loss, n), out = nan(c.length);
		for (int i = 0; i < c.length; i++) {
			if (Double.isNaN(ag[i])) continue;
			out[i] = al[i] == 0 ? 100 : 100 - 100 / (1 + ag[i] / al[i]);
		}
		return out;
	}

	/** [line, signal, hist] */
	public static double[][] macd(double[] c, int fast, int slow, int signal) {
		double[] f = ema(c, fast), s = ema(c, slow), line = new double[c.length];
		for (int i = 0; i < c.length; i++) line[i] = f[i] - s[i];
		double[] sig = ema(line, signal), hist = new double[c.length];
		for (int i = 0; i < c.length; i++) hist[i] = line[i] - sig[i];
		return new double[][] { line, sig, hist };
	}

	/** [upper, middle, lower] */
	public static double[][] bollinger(double[] s, int n, double mult) {
		double[] mid = sma(s, n), sd = stdev(s, n), up = new double[s.length], lo = new double[s.length];
		for (int i = 0; i < s.length; i++) {
			up[i] = mid[i] + mult * sd[i];
			lo[i] = mid[i] - mult * sd[i];
		}
		return new double[][] { up, mid, lo };
	}

	public static double[] trueRange(double[] h, double[] l, double[] c) {
		double[] tr = new double[c.length];
		for (int i = 0; i < c.length; i++) {
			tr[i] = i == 0 ? h[i] - l[i]
					: Math.max(h[i] - l[i], Math.max(Math.abs(h[i] - c[i - 1]), Math.abs(l[i] - c[i - 1])));
		}
		return tr;
	}

	public static double[] atr(double[] h, double[] l, double[] c, int n) {
		return rma(trueRange(h, l, c), n);
	}

	/** [k, d] */
	public static double[][] stoch(double[] h, double[] l, double[] c, int kLen, int smoothK, int dLen) {
		double[] raw = nan(c.length);
		for (int i = kLen - 1; i < c.length; i++) {
			double hh = Double.NEGATIVE_INFINITY, ll = Double.POSITIVE_INFINITY;
			for (int k = 0; k < kLen; k++) {
				hh = Math.max(hh, h[i - k]);
				ll = Math.min(ll, l[i - k]);
			}
			raw[i] = hh == ll ? 50 : 100 * (c[i] - ll) / (hh - ll);
		}
		double[] k = sma(raw, smoothK);
		return new double[][] { k, sma(k, dLen) };
	}

	public static double[] cci(double[] h, double[] l, double[] c, int n) {
		double[] tp = new double[c.length];
		for (int i = 0; i < c.length; i++) tp[i] = (h[i] + l[i] + c[i]) / 3;
		double[] m = sma(tp, n), out = nan(c.length);
		for (int i = n - 1; i < c.length; i++) {
			double md = 0;
			for (int k = 0; k < n; k++) md += Math.abs(tp[i - k] - m[i]);
			md /= n;
			out[i] = md == 0 ? 0 : (tp[i] - m[i]) / (0.015 * md);
		}
		return out;
	}

	/** 직전 n 봉(현재 봉 제외)의 최고값 — 돌파 전략용 (close > HIGHEST(20)) */
	public static double[] highestPrev(double[] h, int n) {
		double[] out = nan(h.length);
		for (int i = n; i < h.length; i++) {
			double m = Double.NEGATIVE_INFINITY;
			for (int k = 1; k <= n; k++) m = Math.max(m, h[i - k]);
			out[i] = m;
		}
		return out;
	}

	/** 직전 n 봉(현재 봉 제외)의 최저값 */
	public static double[] lowestPrev(double[] l, int n) {
		double[] out = nan(l.length);
		for (int i = n; i < l.length; i++) {
			double m = Double.POSITIVE_INFINITY;
			for (int k = 1; k <= n; k++) m = Math.min(m, l[i - k]);
			out[i] = m;
		}
		return out;
	}
}

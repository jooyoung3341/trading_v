package com.trading.view.autotrade.engine;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 조건식(JSON) 전략 해석기. 백테스트와 봇이 같은 클래스를 사용한다.
 *
 * <pre>
 * definition = {
 *   "entryLong":  {"all":[ cond | group ... ]} | null,
 *   "entryShort": {"any":[ ... ]} | null,
 *   "exit":       {"mode":"OPPOSITE_SIGNAL"} | {"mode":"CONDITION","long":group,"short":group} | {"mode":"NONE"},
 *   "stopLoss":   {"type":"NONE"} | {"type":"PERCENT","pct":2} | {"type":"ATR","period":14,"multiplier":2},
 *   "takeProfit": {"type":"NONE"} | {"type":"PERCENT","pct":4} | {"type":"R_MULTIPLE","r":2},
 *   "sizing":     {"type":"EQUITY_PERCENT","pct":100} | {"type":"RISK_PERCENT","pct":1}
 * }
 * cond    = {"left": operand, "op": "GT|GTE|LT|LTE|CROSS_ABOVE|CROSS_BELOW", "right": operand}
 * operand = {"ind":"EMA","args":[20 | "$fast"], "output":"upper"} | {"value": 70 | "$rsiMax"}
 * </pre>
 * 신호는 봉 i 의 종가 기준으로 판단한다(미확정 봉 사용 안 함).
 */
public final class RuleStrategy {

	public static final Set<String> INDICATORS = Set.of("PRICE", "SMA", "EMA", "WMA", "HMA", "RSI", "MACD", "BB", "ATR",
			"STOCH", "CCI", "VOLUME", "HIGHEST", "LOWEST");
	public static final Set<String> OPS = Set.of("GT", "GTE", "LT", "LTE", "CROSS_ABOVE", "CROSS_BELOW");

	public enum Dir { LONG, SHORT }

	private final Map<String, Object> def;
	private final Map<String, Double> params;
	private Bars bars;
	private final Map<String, double[]> cache = new HashMap<>();

	public RuleStrategy(Map<String, Object> definition, Map<String, Double> params) {
		this.def = definition;
		this.params = params;
	}

	/** 데이터 지정 (지표 캐시 초기화) */
	public RuleStrategy prepare(Bars bars) {
		this.bars = bars;
		cache.clear();
		return this;
	}

	/** 정의 검증: 오류가 있으면 IllegalArgumentException (메시지는 사용자에게 그대로 표시) */
	public void validate() {
		if (group("entryLong") == null && group("entryShort") == null) {
			throw new IllegalArgumentException("롱 또는 숏 진입 조건을 하나 이상 지정해야 합니다");
		}
		Bars dummy = new Bars(new long[3], new double[3], new double[3], new double[3], new double[3], new double[3]);
		Bars prev = bars;
		prepare(dummy);
		try {
			for (String k : List.of("entryLong", "entryShort")) {
				if (group(k) != null) evalGroup(group(k), 2);
			}
			Map<String, Object> exit = map(def.get("exit"));
			if (exit != null && "CONDITION".equals(exit.get("mode"))) {
				if (exit.get("long") != null) evalGroup(map(exit.get("long")), 2);
				if (exit.get("short") != null) evalGroup(map(exit.get("short")), 2);
			}
			Map<String, Object> tp = map(def.get("takeProfit"));
			if (tp != null && "R_MULTIPLE".equals(tp.get("type")) && stopType().equals("NONE")) {
				throw new IllegalArgumentException("손익비(R) 익절은 손절 설정이 필요합니다");
			}
			Map<String, Object> sz = map(def.get("sizing"));
			if (sz != null && "RISK_PERCENT".equals(sz.get("type")) && stopType().equals("NONE")) {
				throw new IllegalArgumentException("손실 한도 기준 포지션 크기는 손절 설정이 필요합니다");
			}
		}
		finally {
			if (prev != null) prepare(prev); else { bars = null; cache.clear(); }
		}
	}

	// ------------------------------------------------------------------ 신호

	public boolean entry(Dir d, int i) {
		Map<String, Object> g = group(d == Dir.LONG ? "entryLong" : "entryShort");
		return g != null && evalGroup(g, i);
	}

	public boolean exit(Dir d, int i) {
		Map<String, Object> exit = map(def.get("exit"));
		String mode = exit == null ? "OPPOSITE_SIGNAL" : String.valueOf(exit.getOrDefault("mode", "OPPOSITE_SIGNAL"));
		return switch (mode) {
			case "NONE" -> false;
			case "CONDITION" -> {
				Map<String, Object> g = map(exit.get(d == Dir.LONG ? "long" : "short"));
				yield g != null && evalGroup(g, i);
			}
			default -> entry(d == Dir.LONG ? Dir.SHORT : Dir.LONG, i);
		};
	}

	/** 손절가 (없으면 NaN). i = 신호 봉 */
	public double stopPrice(Dir d, int i, double entry) {
		Map<String, Object> sl = map(def.get("stopLoss"));
		String type = stopType();
		double dist;
		switch (type) {
			case "PERCENT" -> dist = entry * num(sl.get("pct")) / 100.0;
			case "ATR" -> {
				double[] atr = series("ATR|" + (int) num(sl.getOrDefault("period", 14)), () ->
						Ta.atr(bars.high, bars.low, bars.close, (int) num(sl.getOrDefault("period", 14))));
				dist = atr[i] * num(sl.getOrDefault("multiplier", 2));
			}
			default -> { return Double.NaN; }
		}
		if (Double.isNaN(dist) || dist <= 0) return Double.NaN;
		return d == Dir.LONG ? entry - dist : entry + dist;
	}

	/** 익절가 (없으면 NaN) */
	public double takeProfitPrice(Dir d, double entry, double stop) {
		Map<String, Object> tp = map(def.get("takeProfit"));
		if (tp == null) return Double.NaN;
		String type = String.valueOf(tp.getOrDefault("type", "NONE"));
		double dist = switch (type) {
			case "PERCENT" -> entry * num(tp.get("pct")) / 100.0;
			case "R_MULTIPLE" -> Double.isNaN(stop) ? Double.NaN : Math.abs(entry - stop) * num(tp.get("r"));
			default -> Double.NaN;
		};
		if (Double.isNaN(dist) || dist <= 0) return Double.NaN;
		return d == Dir.LONG ? entry + dist : entry - dist;
	}

	/** 진입 수량: equity 기준, 레버리지 한도(equity × leverage) 이내 */
	public double quantity(double equity, double entry, double stop, int leverage) {
		Map<String, Object> sz = map(def.get("sizing"));
		String type = sz == null ? "EQUITY_PERCENT" : String.valueOf(sz.getOrDefault("type", "EQUITY_PERCENT"));
		double pct = sz == null ? 100 : num(sz.getOrDefault("pct", 100));
		double maxNotional = equity * leverage;
		double qty;
		if ("RISK_PERCENT".equals(type) && !Double.isNaN(stop) && Math.abs(entry - stop) > 0) {
			qty = equity * pct / 100.0 / Math.abs(entry - stop);
		} else {
			qty = equity * Math.min(pct, 100) / 100.0 * leverage / entry;
		}
		return Math.max(0, Math.min(qty, maxNotional / entry));
	}

	private String stopType() {
		Map<String, Object> sl = map(def.get("stopLoss"));
		return sl == null ? "NONE" : String.valueOf(sl.getOrDefault("type", "NONE"));
	}

	// ------------------------------------------------------------------ 조건 평가

	private Map<String, Object> group(String key) {
		Map<String, Object> g = map(def.get(key));
		if (g == null) return null;
		List<?> items = list(g.containsKey("all") ? g.get("all") : g.get("any"));
		return items == null || items.isEmpty() ? null : g;
	}

	private boolean evalGroup(Map<String, Object> g, int i) {
		boolean all = g.containsKey("all");
		List<?> items = list(all ? g.get("all") : g.get("any"));
		if (items == null || items.isEmpty()) return false;
		for (Object o : items) {
			Map<String, Object> item = map(o);
			boolean v = (item.containsKey("all") || item.containsKey("any")) ? evalGroup(item, i) : evalCond(item, i);
			if (all && !v) return false;
			if (!all && v) return true;
		}
		return all;
	}

	private boolean evalCond(Map<String, Object> c, int i) {
		String op = String.valueOf(c.get("op"));
		if (!OPS.contains(op)) throw new IllegalArgumentException("알 수 없는 연산자: " + op);
		double[] l = operand(map(c.get("left"))), r = operand(map(c.get("right")));
		if (i >= l.length) return false;
		double a = l[i], b = r[i];
		if (Double.isNaN(a) || Double.isNaN(b)) return false;
		return switch (op) {
			case "GT" -> a > b;
			case "GTE" -> a >= b;
			case "LT" -> a < b;
			case "LTE" -> a <= b;
			case "CROSS_ABOVE" -> i > 0 && !Double.isNaN(l[i - 1]) && !Double.isNaN(r[i - 1]) && l[i - 1] <= r[i - 1] && a > b;
			case "CROSS_BELOW" -> i > 0 && !Double.isNaN(l[i - 1]) && !Double.isNaN(r[i - 1]) && l[i - 1] >= r[i - 1] && a < b;
			default -> false;
		};
	}

	/** 피연산자 → 시계열. "offset": N 이면 N봉 전 값 (예: HMA 의 직전 값과 비교해 방향 전환 판단) */
	private double[] operand(Map<String, Object> o) {
		if (o == null) throw new IllegalArgumentException("조건의 비교 대상이 비어 있습니다");
		int offset = o.get("offset") == null ? 0 : (int) resolve(o.get("offset"));
		if (offset < 0 || offset > 100) throw new IllegalArgumentException("N봉 전 값은 0~100 사이여야 합니다");
		double[] base = operandNow(o);
		if (offset == 0) return base;
		return series("OFF|" + offset + "|" + System.identityHashCode(base), () -> {
			double[] a = Ta.nan(base.length);
			System.arraycopy(base, 0, a, offset, Math.max(0, base.length - offset));
			return a;
		});
	}

	private double[] operandNow(Map<String, Object> o) {
		if (o.containsKey("value")) {
			double v = resolve(o.get("value"));
			return series("VALUE|" + v, () -> { double[] a = new double[bars.size]; java.util.Arrays.fill(a, v); return a; });
		}
		String ind = String.valueOf(o.get("ind")).toUpperCase();
		if (!INDICATORS.contains(ind)) throw new IllegalArgumentException("알 수 없는 지표: " + ind);
		List<?> args = o.get("args") instanceof List<?> l ? l : List.of();
		int a0 = args.size() > 0 ? (int) resolve(args.get(0)) : 0;
		int a1 = args.size() > 1 ? (int) resolve(args.get(1)) : 0;
		double a1d = args.size() > 1 ? resolve(args.get(1)) : 0;
		int a2 = args.size() > 2 ? (int) resolve(args.get(2)) : 0;
		String out = o.get("output") == null ? "" : String.valueOf(o.get("output")).toLowerCase();
		double[] c = bars.close;
		return switch (ind) {
			case "PRICE" -> switch (out) {
				case "open" -> bars.open;
				case "high" -> bars.high;
				case "low" -> bars.low;
				default -> c;
			};
			case "VOLUME" -> bars.volume;
			case "SMA" -> series("SMA|" + req(a0, ind), () -> Ta.sma(c, a0));
			case "EMA" -> series("EMA|" + req(a0, ind), () -> Ta.ema(c, a0));
			case "WMA" -> series("WMA|" + req(a0, ind), () -> Ta.wma(c, a0));
			case "HMA" -> series("HMA|" + req(a0, ind), () -> Ta.hma(c, a0));
			case "RSI" -> series("RSI|" + req(a0, ind), () -> Ta.rsi(c, a0));
			case "ATR" -> series("ATR|" + req(a0, ind), () -> Ta.atr(bars.high, bars.low, c, a0));
			case "CCI" -> series("CCI|" + req(a0, ind), () -> Ta.cci(bars.high, bars.low, c, a0));
			case "HIGHEST" -> series("HIGHEST|" + req(a0, ind), () -> Ta.highestPrev(bars.high, a0));
			case "LOWEST" -> series("LOWEST|" + req(a0, ind), () -> Ta.lowestPrev(bars.low, a0));
			case "MACD" -> {
				int f = a0 > 0 ? a0 : 12, s = a1 > 0 ? a1 : 26, g = a2 > 0 ? a2 : 9;
				int idx = out.equals("signal") ? 1 : out.equals("hist") ? 2 : 0;
				yield series("MACD|" + f + "|" + s + "|" + g + "|" + idx, () -> Ta.macd(c, f, s, g)[idx]);
			}
			case "BB" -> {
				int n = a0 > 0 ? a0 : 20;
				double m = a1d > 0 ? a1d : 2;
				int idx = out.equals("upper") ? 0 : out.equals("lower") ? 2 : 1;
				yield series("BB|" + n + "|" + m + "|" + idx, () -> Ta.bollinger(c, n, m)[idx]);
			}
			case "STOCH" -> {
				int k = a0 > 0 ? a0 : 14, sk = a1 > 0 ? a1 : 1, d = a2 > 0 ? a2 : 3;
				int idx = out.equals("d") ? 1 : 0;
				yield series("STOCH|" + k + "|" + sk + "|" + d + "|" + idx, () -> Ta.stoch(bars.high, bars.low, c, k, sk, d)[idx]);
			}
			default -> throw new IllegalArgumentException("알 수 없는 지표: " + ind);
		};
	}

	private int req(int period, String ind) {
		if (period < 1 || period > 1000) throw new IllegalArgumentException(ind + " 기간은 1~1000 이어야 합니다");
		return period;
	}

	private double[] series(String key, java.util.function.Supplier<double[]> f) {
		return cache.computeIfAbsent(key, k -> f.get());
	}

	private double resolve(Object v) {
		if (v instanceof Number n) return n.doubleValue();
		String s = String.valueOf(v).trim();
		if (s.startsWith("$")) {
			Double p = params.get(s.substring(1));
			if (p == null) throw new IllegalArgumentException("정의되지 않은 파라미터: " + s);
			return p;
		}
		try {
			return Double.parseDouble(s);
		}
		catch (NumberFormatException e) {
			throw new IllegalArgumentException("숫자가 아닙니다: " + s);
		}
	}

	private double num(Object v) {
		return v == null ? Double.NaN : resolve(v);
	}

	@SuppressWarnings("unchecked")
	private static Map<String, Object> map(Object o) {
		return o instanceof Map<?, ?> m ? (Map<String, Object>) m : null;
	}

	private static List<?> list(Object o) {
		return o instanceof List<?> l ? l : null;
	}
}

package com.trading.view.market.today;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.ToDoubleFunction;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import com.trading.view.common.error.BusinessException;
import com.trading.view.common.error.ErrorCode;
import com.trading.view.common.util.TtlCache;
import com.trading.view.exchange.ExchangeType;
import com.trading.view.exchange.binance.BinanceFuturesClient;
import com.trading.view.exchange.dto.ExCandle;
import com.trading.view.market.application.MarketService;
import com.trading.view.market.application.MarketService.TickerView;

import jakarta.annotation.PreDestroy;

/**
 * 오늘의 코인 — 원화 시가총액 1조원 이상인 Binance USDT 무기한 선물 중 24시간 거래대금 상위 30개.
 * BTC·ETH 는 순위와 별도로 항상 맨 위에 고정한다.
 *
 * 데이터: 시가총액·도미넌스 = CoinGecko (30분 캐시, 실패 시 직전 값 유지), 시세·거래대금 = Binance 24h 시세,
 * 펀딩 = premiumIndex (1분), 24시간 추이·OI 24h 변화 = 코인별 1시간봉/OI 이력 (5분 캐시).
 */
@Service
public class TodayCoinService {

	private static final Logger log = LoggerFactory.getLogger(TodayCoinService.class);

	static final double MIN_MCAP_KRW = 1e12;   // 시가총액 1조원
	static final int TOP_N = 30;
	static final List<String> PINNED = List.of("BTC", "ETH");
	/** 스테이블코인은 대상에서 제외 (가격 변동이 없어 순위 의미 없음) */
	private static final Set<String> STABLES = Set.of("USDT", "USDC", "FDUSD", "DAI", "TUSD", "USDE", "USDS", "USD1",
			"PYUSD", "USDP", "BUSD", "RLUSD", "USDD", "FRAX", "GUSD", "EURC", "USDF", "USDTB", "BFUSD", "USYC");
	/** Binance 선물 기초자산 앞의 단위 배수 (1000PEPE, 1MBABYDOGE 등) */
	private static final Pattern MULTIPLIER = Pattern.compile("^(1000000|100000|10000|1000|100|1M)([A-Z0-9]+)$");

	private static final long MCAP_TTL_MS = 30 * 60_000L;

	private final MarketService marketService;
	private final BinanceFuturesClient binance;
	private final CoinGeckoClient coinGecko;
	private final TtlCache cache = new TtlCache();
	private final ExecutorService pool = Executors.newFixedThreadPool(8, r -> {
		Thread t = new Thread(r, "today-coins-fetch");
		t.setDaemon(true);
		return t;
	});

	private volatile McapSnapshot mcap;   // 마지막으로 성공한 CoinGecko 스냅샷

	public TodayCoinService(MarketService marketService, BinanceFuturesClient binance, CoinGeckoClient coinGecko) {
		this.marketService = marketService;
		this.binance = binance;
		this.coinGecko = coinGecko;
	}

	@PreDestroy
	void shutdown() {
		pool.shutdownNow();
	}

	// =====================================================================
	// 시가총액 (CoinGecko)
	// =====================================================================

	record CgCoin(String id, String symbol, String name, double priceKrw, double mcapKrw, int rank, Double mcapChange24hPct) {
	}

	record McapSnapshot(long time, Map<String, CgCoin> bySymbol, double usdtKrw, Map<String, Object> global) {
	}

	private McapSnapshot mcapSnapshot() {
		McapSnapshot cur = mcap;
		if (cur != null && System.currentTimeMillis() - cur.time() < MCAP_TTL_MS) {
			return cur;
		}
		synchronized (this) {
			cur = mcap;
			if (cur != null && System.currentTimeMillis() - cur.time() < MCAP_TTL_MS) {
				return cur;
			}
			try {
				mcap = fetchMcap();
			}
			catch (Exception e) {
				log.warn("CoinGecko 시가총액 조회 실패: {}", e.getMessage());
				if (cur == null) {
					throw new BusinessException(ErrorCode.EXCHANGE_ERROR, "시가총액 데이터를 가져오지 못했습니다 (CoinGecko). 잠시 후 다시 시도하세요.");
				}
				// 직전 값을 1분 더 사용 (호출 제한에 걸렸을 때 매 요청마다 재시도하지 않도록)
				mcap = new McapSnapshot(cur.time() + 60_000L, cur.bySymbol(), cur.usdtKrw(), cur.global());
			}
			return mcap;
		}
	}

	private McapSnapshot fetchMcap() {
		List<Map<String, Object>> rows = coinGecko.markets("krw", 250, 1);
		Map<String, CgCoin> bySymbol = new HashMap<>();
		double usdtKrw = 0;
		for (Map<String, Object> r : rows) {
			String sym = String.valueOf(r.get("symbol")).toUpperCase(Locale.ROOT);
			double mc = num(r.get("market_cap"));
			CgCoin c = new CgCoin(String.valueOf(r.get("id")), sym, String.valueOf(r.get("name")), num(r.get("current_price")),
					mc, (int) num(r.get("market_cap_rank")), numOrNull(r.get("market_cap_change_percentage_24h")));
			// 같은 심볼이 여럿이면 시가총액이 가장 큰 것 (목록이 시총 내림차순이므로 처음 것)
			bySymbol.putIfAbsent(sym, c);
			if ("tether".equals(c.id())) {
				usdtKrw = c.priceKrw();
			}
		}
		Map<String, Object> global;
		try {
			global = coinGecko.global();
		}
		catch (Exception e) {
			log.warn("CoinGecko global 조회 실패: {}", e.getMessage());
			global = mcap != null ? mcap.global() : Map.of();
		}
		return new McapSnapshot(System.currentTimeMillis(), bySymbol, usdtKrw, global);
	}

	// =====================================================================
	// 목록
	// =====================================================================

	public Map<String, Object> today() {
		return cache.get("today", 10_000, this::build);
	}

	private Map<String, Object> build() {
		McapSnapshot snap = mcapSnapshot();
		double usdtKrw = snap.usdtKrw() > 0 ? snap.usdtKrw() : 1_350;

		// 1) 대상: USDT 무기한 선물 중 원화 시총 1조원 이상 (스테이블 제외, 같은 코인 중복 심볼은 거래대금 큰 것)
		List<Row> universe = new ArrayList<>();
		Set<String> seen = new java.util.HashSet<>();
		for (TickerView t : marketService.tickers(ExchangeType.BINANCE_FUTURES, "PERPETUAL", "USDT")) {
			String base = cgSymbol(t.baseAsset());
			CgCoin c = snap.bySymbol().get(base);
			if (c == null || c.mcapKrw() < MIN_MCAP_KRW || STABLES.contains(base) || t.lastPrice() == null) {
				continue;
			}
			if (!seen.add(base)) {
				continue; // 티커 목록이 거래대금 내림차순이므로 첫 번째가 대표 심볼
			}
			universe.add(new Row(t, c, base, usdtKrw));
		}

		// 2) 표시: BTC·ETH 고정 + 나머지 거래대금 상위 30
		List<Row> pinned = PINNED.stream()
				.map(p -> universe.stream().filter(r -> r.base.equals(p)).findFirst().orElse(null))
				.filter(r -> r != null).toList();
		List<Row> ranked = universe.stream().filter(r -> !PINNED.contains(r.base))
				.sorted(Comparator.comparingDouble((Row r) -> r.volumeUsdt).reversed())
				.limit(TOP_N).toList();
		List<Row> shown = new ArrayList<>(pinned);
		shown.addAll(ranked);

		enrich(shown);
		score(shown);

		Map<String, Object> out = new LinkedHashMap<>();
		out.put("time", Instant.now().toEpochMilli());
		out.put("mcapTime", snap.time());
		out.put("usdtKrw", usdtKrw);
		out.put("minMcapKrw", MIN_MCAP_KRW);
		out.put("summary", summary(universe, usdtKrw));
		out.put("dominance", dominance(snap));
		out.put("pinned", pinned.stream().map(r -> r.toMap(true)).toList());
		out.put("coins", ranked.stream().map(r -> r.toMap(false)).toList());
		return out;
	}

	/** 펀딩·24시간 추이·OI 24h (코인별 병렬, 캐시) */
	private void enrich(List<Row> rows) {
		Map<String, Double> funding = cache.get("funding", 60_000L, () -> {
			try {
				return binance.publicList("/fapi/v1/premiumIndex", Map.of()).stream()
						.filter(r -> r.get("lastFundingRate") != null)
						.collect(Collectors.toMap(r -> String.valueOf(r.get("symbol")),
								r -> num(r.get("lastFundingRate")) * 100, (a, b) -> a));
			}
			catch (Exception e) {
				log.debug("펀딩 조회 실패: {}", e.getMessage());
				return Map.<String, Double>of();
			}
		});
		List<CompletableFuture<Void>> jobs = rows.stream().map(r -> CompletableFuture.runAsync(() -> {
			r.fundingPct = funding.get(r.symbol);
			r.spark = cache.get("spark:" + r.symbol, 5 * 60_000L, () -> {
				try {
					return marketService.candles(ExchangeType.BINANCE_FUTURES, r.symbol, "1h", null, null, 25).stream()
							.map(ExCandle::close).map(BigDecimal::doubleValue).toList();
				}
				catch (Exception e) {
					return List.<Double>of();
				}
			});
			r.oi24hPct = cache.get("oi:" + r.symbol, 5 * 60_000L, () -> {
				try {
					List<Map<String, Object>> oi = binance.publicList("/futures/data/openInterestHist",
							Map.of("symbol", r.symbol, "period", "1h", "limit", 25));
					if (oi.size() < 2) {
						return null;
					}
					double a = num(oi.get(0).get("sumOpenInterest")), b = num(oi.get(oi.size() - 1).get("sumOpenInterest"));
					return a > 0 ? (b - a) / a * 100 : null;
				}
				catch (Exception e) {
					return null;
				}
			});
		}, pool)).toList();
		jobs.forEach(CompletableFuture::join);
	}

	/**
	 * HOT 점수 (0~100): 표시 코인 안에서 거래대금·등락폭(절대값)·회전율·변동폭 각각의 백분위 평균.
	 */
	static void score(List<Row> rows) {
		double[] s = new double[rows.size()];
		List<ToDoubleFunction<Row>> keys = List.of(r -> r.volumeUsdt, r -> Math.abs(r.changePct), r -> r.turnoverPct,
				r -> r.rangePct);
		for (ToDoubleFunction<Row> k : keys) {
			double[] pr = percentile(rows, k);
			for (int i = 0; i < s.length; i++) {
				s[i] += pr[i] / keys.size();
			}
		}
		for (int i = 0; i < s.length; i++) {
			rows.get(i).hot = (int) Math.round(s[i] * 100);
		}
		// 거래대금 상위 5 표시
		rows.stream().sorted(Comparator.comparingDouble((Row r) -> r.volumeUsdt).reversed()).limit(5)
				.forEach(r -> r.volumeTop = true);
	}

	/** 0(최저)~1(최고) 순위 백분위, 같은 값은 같은 순위 */
	private static double[] percentile(List<Row> rows, ToDoubleFunction<Row> key) {
		int n = rows.size();
		double[] out = new double[n];
		if (n <= 1) {
			return out;
		}
		double[] v = rows.stream().mapToDouble(key).toArray();
		for (int i = 0; i < n; i++) {
			int below = 0;
			for (int j = 0; j < n; j++) {
				if (v[j] < v[i]) {
					below++;
				}
			}
			out[i] = below / (double) (n - 1);
		}
		return out;
	}

	private static Map<String, Object> summary(List<Row> universe, double usdtKrw) {
		Map<String, Object> m = new LinkedHashMap<>();
		m.put("count", universe.size());
		m.put("up", universe.stream().filter(r -> r.changePct > 0).count());
		m.put("down", universe.stream().filter(r -> r.changePct < 0).count());
		double mcSum = universe.stream().mapToDouble(r -> r.mcapKrw).sum();
		m.put("weightedChangePct", mcSum > 0 ? universe.stream().mapToDouble(r -> r.changePct * r.mcapKrw).sum() / mcSum : null);
		double vol = universe.stream().mapToDouble(r -> r.volumeUsdt).sum();
		m.put("volumeUsdt", vol);
		m.put("volumeKrw", vol * usdtKrw);
		return m;
	}

	/** 도미넌스 + 24시간 전 대비 변화 추정 (코인 시총 변화율과 전체 시총 변화율로 역산) */
	private static Map<String, Object> dominance(McapSnapshot snap) {
		Map<String, Object> g = snap.global();
		Map<String, Object> m = new LinkedHashMap<>();
		if (g == null || g.isEmpty()) {
			return m;
		}
		Map<?, ?> pct = g.get("market_cap_percentage") instanceof Map<?, ?> p ? p : Map.of();
		Map<?, ?> total = g.get("total_market_cap") instanceof Map<?, ?> t ? t : Map.of();
		double btc = num(pct.get("btc")), eth = num(pct.get("eth"));
		double stable = num(pct.get("usdt")) + num(pct.get("usdc"));
		Double totalChg = numOrNull(g.get("market_cap_change_percentage_24h_usd"));
		Double btcChg = prevDelta(btc, coinChange(snap, "BTC"), totalChg);
		Double ethChg = prevDelta(eth, coinChange(snap, "ETH"), totalChg);
		m.put("btc", btc);
		m.put("btcChange", btcChg);
		m.put("eth", eth);
		m.put("ethChange", ethChg);
		m.put("alt", 100 - btc - eth);
		m.put("altChange", btcChg != null && ethChg != null ? -(btcChg + ethChg) : null);
		m.put("altExStable", 100 - btc - eth - stable);
		m.put("stable", stable);
		m.put("totalKrw", num(total.get("krw")));
		m.put("totalChangePct", totalChg);
		return m;
	}

	private static Double coinChange(McapSnapshot snap, String sym) {
		CgCoin c = snap.bySymbol().get(sym);
		return c != null ? c.mcapChange24hPct() : null;
	}

	/** 현재 점유율 d(%) 와 코인·전체 24h 변화율로 24시간 전 점유율을 구해 차이(%p) */
	private static Double prevDelta(double d, Double coinChg, Double totalChg) {
		if (coinChg == null || totalChg == null || d <= 0) {
			return null;
		}
		double prev = d * (1 + totalChg / 100) / (1 + coinChg / 100);
		return d - prev;
	}

	// =====================================================================
	// 행
	// =====================================================================

	static final class Row {
		final String symbol, base, asset, name;
		final int pricePrecision, mcapRank;
		final BigDecimal price;
		final double changePct, rangePct, volumeUsdt, volumeKrw, mcapKrw, turnoverPct;
		Double fundingPct, oi24hPct;
		List<Double> spark = List.of();
		int hot;
		boolean volumeTop;

		Row(TickerView t, CgCoin c, String base, double usdtKrw) {
			this.symbol = t.symbol();
			this.base = base;
			this.asset = t.baseAsset();
			this.name = c.name();
			this.pricePrecision = t.pricePrecision();
			this.price = t.lastPrice();
			this.changePct = t.changePercent() != null ? t.changePercent().doubleValue() : 0;
			double hi = t.highPrice() != null ? t.highPrice().doubleValue() : 0;
			double lo = t.lowPrice() != null ? t.lowPrice().doubleValue() : 0;
			this.rangePct = lo > 0 ? (hi - lo) / lo * 100 : 0;
			this.volumeUsdt = t.quoteVolume() != null ? t.quoteVolume().doubleValue() : 0;
			this.volumeKrw = volumeUsdt * usdtKrw;
			this.mcapKrw = c.mcapKrw();
			this.mcapRank = c.rank();
			this.turnoverPct = mcapKrw > 0 ? volumeKrw / mcapKrw * 100 : 0;
		}

		/** 비교·테스트용 */
		Row(String base, double volumeUsdt, double changePct, double turnoverPct, double rangePct) {
			this.symbol = base + "USDT";
			this.base = base;
			this.asset = base;
			this.name = base;
			this.pricePrecision = 2;
			this.mcapRank = 0;
			this.price = BigDecimal.ONE;
			this.changePct = changePct;
			this.rangePct = rangePct;
			this.volumeUsdt = volumeUsdt;
			this.volumeKrw = volumeUsdt;
			this.mcapKrw = 0;
			this.turnoverPct = turnoverPct;
		}

		Map<String, Object> toMap(boolean pinned) {
			Map<String, Object> m = new LinkedHashMap<>();
			m.put("symbol", symbol);
			m.put("base", base);
			m.put("asset", asset); // 거래소 표기 (1000PEPE 등, 가격 단위와 일치)
			m.put("name", name);
			m.put("pinned", pinned);
			m.put("price", price);
			m.put("pricePrecision", pricePrecision);
			m.put("changePct", changePct);
			m.put("rangePct", rangePct);
			m.put("volumeUsdt", volumeUsdt);
			m.put("volumeKrw", volumeKrw);
			m.put("mcapKrw", mcapKrw);
			m.put("mcapRank", mcapRank);
			m.put("turnoverPct", turnoverPct);
			m.put("fundingPct", fundingPct);
			m.put("oi24hPct", oi24hPct);
			m.put("spark", spark);
			m.put("hot", hot);
			m.put("tags", tags(pinned));
			return m;
		}

		/** 특징 태그: [코드, 문구] */
		List<List<String>> tags(boolean pinned) {
			List<List<String>> t = new ArrayList<>();
			if (pinned) t.add(List.of("base", "기준"));
			if (changePct >= 5) t.add(List.of("up", "강세"));
			if (changePct <= -5) t.add(List.of("down", "약세"));
			if (volumeTop) t.add(List.of("info", "거래대금 상위"));
			if (turnoverPct >= 8) t.add(List.of("info", "시총에 비해 거래 많음"));
			if (rangePct >= 12) t.add(List.of("info", "변동성 큼"));
			if (fundingPct != null && fundingPct >= 0.05) t.add(List.of("warn", "롱 펀딩 과열"));
			if (fundingPct != null && fundingPct <= -0.05) t.add(List.of("warn", "숏 펀딩 과열"));
			if (oi24hPct != null && oi24hPct >= 15) t.add(List.of("info", "미결제약정 급증"));
			return t;
		}
	}

	// =====================================================================
	// helpers
	// =====================================================================

	/** Binance 기초자산 → CoinGecko 심볼 (1000PEPE → PEPE) */
	static String cgSymbol(String baseAsset) {
		String b = baseAsset.toUpperCase(Locale.ROOT);
		Matcher m = MULTIPLIER.matcher(b);
		return m.matches() ? m.group(2) : b;
	}

	private static double num(Object o) {
		Double d = numOrNull(o);
		return d != null ? d : 0;
	}

	private static Double numOrNull(Object o) {
		if (o == null) {
			return null;
		}
		if (o instanceof Number n) {
			return n.doubleValue();
		}
		try {
			return Double.parseDouble(String.valueOf(o));
		}
		catch (NumberFormatException e) {
			return null;
		}
	}
}

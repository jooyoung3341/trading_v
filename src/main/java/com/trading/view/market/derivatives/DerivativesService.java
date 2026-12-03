package com.trading.view.market.derivatives;

import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Supplier;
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
 * 시장 데이터(파생 지표) — 미결제약정, 롱숏비율(탑 계정/탑 포지션/전체 계정), 테이커 매수·매도, 펀딩비, 베이시스.
 * Binance 공개 엔드포인트(/futures/data/*)는 IP 당 5분 1000회 제한, 데이터는 최소 5분 단위·최근 30일까지만 제공.
 * → 모든 응답을 캐시한다 (요약 10초, 시계열 60초, 코인 비교표 3분).
 */
@Service
public class DerivativesService {

	private static final Logger log = LoggerFactory.getLogger(DerivativesService.class);

	public static final Set<String> PERIODS = Set.of("5m", "15m", "30m", "1h", "2h", "4h", "6h", "12h", "1d");
	private static final Map<String, Long> PERIOD_MS = Map.of("5m", 300_000L, "15m", 900_000L, "30m", 1_800_000L,
			"1h", 3_600_000L, "2h", 7_200_000L, "4h", 14_400_000L, "6h", 21_600_000L, "12h", 43_200_000L, "1d", 86_400_000L);
	private static final long MAX_HISTORY_MS = 30L * 86_400_000L; // Binance 제공 한도
	private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);

	private static final String OI_NOW = "/fapi/v1/openInterest";
	private static final String OI_HIST = "/futures/data/openInterestHist";
	private static final String TOP_ACCOUNT = "/futures/data/topLongShortAccountRatio";
	private static final String TOP_POSITION = "/futures/data/topLongShortPositionRatio";
	private static final String GLOBAL_ACCOUNT = "/futures/data/globalLongShortAccountRatio";
	private static final String TAKER = "/futures/data/takerlongshortRatio";
	private static final String BASIS = "/futures/data/basis";
	private static final String PREMIUM = "/fapi/v1/premiumIndex";
	private static final String FUNDING_HIST = "/fapi/v1/fundingRate";
	private static final String FUNDING_INFO = "/fapi/v1/fundingInfo";

	private final BinanceFuturesClient binance;
	private final MarketService marketService;
	private final TtlCache cache = new TtlCache();
	private final ExecutorService pool = Executors.newFixedThreadPool(8, r -> {
		Thread t = new Thread(r, "derivatives-fetch");
		t.setDaemon(true);
		return t;
	});

	public DerivativesService(BinanceFuturesClient binance, MarketService marketService) {
		this.binance = binance;
		this.marketService = marketService;
	}

	@PreDestroy
	void shutdown() {
		pool.shutdownNow();
	}

	// =====================================================================
	// 요약 (선택 코인)
	// =====================================================================

	public Map<String, Object> summary(String symbol) {
		String s = normalize(symbol);
		return cache.get("summary:" + s, 10_000, () -> buildSummary(s));
	}

	private Map<String, Object> buildSummary(String s) {
		var premium = async(() -> binance.publicObject(PREMIUM, Map.of("symbol", s)));
		var oiNow = async(() -> binance.publicObject(OI_NOW, Map.of("symbol", s)));
		var oi1h = async(() -> hist(OI_HIST, s, "5m", 13));     // 최근 1시간 (5분 × 12)
		var oi24h = async(() -> hist(OI_HIST, s, "1h", 25));    // 최근 24시간
		var topAcc = async(() -> last(hist(TOP_ACCOUNT, s, "5m", 1)));
		var topPos = async(() -> last(hist(TOP_POSITION, s, "5m", 1)));
		var global = async(() -> last(hist(GLOBAL_ACCOUNT, s, "5m", 1)));
		var taker = async(() -> last(hist(TAKER, s, "5m", 1)));
		var basis = async(() -> last(binance.publicList(BASIS,
				Map.of("pair", s, "contractType", "PERPETUAL", "period", "5m", "limit", 1))));
		var price1h = async(() -> marketService.candles(ExchangeType.BINANCE_FUTURES, s, "5m", null, null, 13));

		Map<String, Object> out = new LinkedHashMap<>();
		out.put("symbol", s);
		out.put("time", Instant.now().toEpochMilli());

		TickerView ticker = marketService.tickers(ExchangeType.BINANCE_FUTURES, null, null).stream()
				.filter(t -> t.symbol().equals(s)).findFirst().orElse(null);
		out.put("lastPrice", ticker != null ? ticker.lastPrice() : null);
		out.put("priceChange24hPct", ticker != null ? ticker.changePercent() : null);
		out.put("quoteVolume24h", ticker != null ? ticker.quoteVolume() : null);

		// 미결제약정
		Map<String, Object> oi = new LinkedHashMap<>();
		Map<String, Object> now = join(oiNow);
		Map<String, Object> p = join(premium);
		BigDecimal oiQty = now != null ? bd(now.get("openInterest")) : null;
		BigDecimal mark = p != null ? bd(p.get("markPrice")) : null;
		oi.put("qty", oiQty);
		oi.put("value", oiQty != null && mark != null ? oiQty.multiply(mark).setScale(0, RoundingMode.HALF_UP) : null);
		oi.put("change1hPct", changePct(join(oi1h), "sumOpenInterest"));
		oi.put("change24hPct", changePct(join(oi24h), "sumOpenInterest"));
		out.put("openInterest", oi);

		// 펀딩
		Map<String, Object> funding = new LinkedHashMap<>();
		if (p != null) {
			BigDecimal rate = bd(p.get("lastFundingRate"));
			int intervalH = fundingIntervalHours().getOrDefault(s, 8);
			funding.put("rate", rate);
			funding.put("ratePct", rate != null ? rate.multiply(HUNDRED).setScale(4, RoundingMode.HALF_UP) : null);
			funding.put("annualizedPct", rate != null
					? rate.multiply(BigDecimal.valueOf(24.0 / intervalH * 365)).multiply(HUNDRED).setScale(2, RoundingMode.HALF_UP) : null);
			funding.put("intervalHours", intervalH);
			funding.put("nextFundingTime", p.get("nextFundingTime"));
			funding.put("markPrice", mark);
			funding.put("indexPrice", bd(p.get("indexPrice")));
		}
		out.put("funding", funding);

		out.put("topAccount", ratio(join(topAcc)));
		out.put("topPosition", ratio(join(topPos)));
		out.put("globalAccount", ratio(join(global)));

		Map<String, Object> t = join(taker);
		Map<String, Object> takerOut = new LinkedHashMap<>();
		if (t != null) {
			takerOut.put("buyVol", bd(t.get("buyVol")));
			takerOut.put("sellVol", bd(t.get("sellVol")));
			takerOut.put("ratio", bd(t.get("buySellRatio")));
			takerOut.put("time", t.get("timestamp"));
		}
		out.put("taker", takerOut);

		Map<String, Object> b = join(basis);
		Map<String, Object> basisOut = new LinkedHashMap<>();
		if (b != null) {
			basisOut.put("basis", bd(b.get("basis")));
			basisOut.put("basisRatePct", bd(b.get("basisRate")) != null
					? bd(b.get("basisRate")).multiply(HUNDRED).setScale(4, RoundingMode.HALF_UP) : null);
			basisOut.put("indexPrice", bd(b.get("indexPrice")));
			basisOut.put("futuresPrice", bd(b.get("futuresPrice")));
		}
		out.put("basis", basisOut);

		// 가격·OI 1시간 변화로 시장 상태 해석
		List<ExCandle> pc = join(price1h);
		BigDecimal priceChg = pc != null && pc.size() >= 2
				? pct(pc.get(0).open(), pc.get(pc.size() - 1).close()) : null;
		out.put("interpretation", interpret(priceChg, (BigDecimal) oi.get("change1hPct")));
		return out;
	}

	/**
	 * 가격과 미결제약정 동시 변화로 본 포지션 흐름 (1시간 기준).
	 * OI 변화가 ±0.2% 미만이면 뚜렷한 유입/이탈 없음으로 본다.
	 */
	static Map<String, Object> interpret(BigDecimal priceChgPct, BigDecimal oiChgPct) {
		Map<String, Object> m = new LinkedHashMap<>();
		m.put("priceChangePct", priceChgPct);
		m.put("oiChangePct", oiChgPct);
		if (priceChgPct == null || oiChgPct == null) {
			m.put("code", "UNKNOWN");
			m.put("label", "데이터 부족");
			m.put("description", "");
			return m;
		}
		boolean priceUp = priceChgPct.signum() >= 0;
		if (oiChgPct.abs().compareTo(new BigDecimal("0.2")) < 0) {
			m.put("code", "FLAT_OI");
			m.put("label", priceUp ? "관망 속 상승" : "관망 속 하락");
			m.put("description", "미결제약정 변화가 작아 새 포지션 유입·이탈이 뚜렷하지 않습니다.");
		}
		else if (priceUp && oiChgPct.signum() > 0) {
			m.put("code", "NEW_LONGS");
			m.put("label", "신규 롱 유입");
			m.put("description", "가격 상승과 함께 미결제약정이 늘어 새 매수 포지션이 들어오고 있습니다.");
		}
		else if (priceUp) {
			m.put("code", "SHORT_COVERING");
			m.put("label", "숏 청산 (숏 스퀴즈)");
			m.put("description", "가격은 오르는데 미결제약정이 줄어 숏 포지션이 정리되며 오르고 있습니다.");
		}
		else if (oiChgPct.signum() > 0) {
			m.put("code", "NEW_SHORTS");
			m.put("label", "신규 숏 유입");
			m.put("description", "가격 하락과 함께 미결제약정이 늘어 새 매도 포지션이 들어오고 있습니다.");
		}
		else {
			m.put("code", "LONG_LIQUIDATION");
			m.put("label", "롱 청산");
			m.put("description", "가격이 내리며 미결제약정이 줄어 롱 포지션이 정리되고 있습니다.");
		}
		return m;
	}

	// =====================================================================
	// 시계열 (차트)
	// =====================================================================

	public Map<String, Object> history(String symbol, String period, int limit) {
		String s = normalize(symbol);
		if (!PERIODS.contains(period)) {
			throw new BusinessException(ErrorCode.VALIDATION_FAILED, "지원하지 않는 기간: " + period);
		}
		long periodMs = PERIOD_MS.get(period);
		int n = (int) Math.max(2, Math.min(Math.min(limit, 500), MAX_HISTORY_MS / periodMs));
		return cache.get("history:" + s + ":" + period + ":" + n, 60_000, () -> buildHistory(s, period, periodMs, n));
	}

	private Map<String, Object> buildHistory(String s, String period, long periodMs, int n) {
		var oi = async(() -> hist(OI_HIST, s, period, n));
		var topAcc = async(() -> hist(TOP_ACCOUNT, s, period, n));
		var topPos = async(() -> hist(TOP_POSITION, s, period, n));
		var global = async(() -> hist(GLOBAL_ACCOUNT, s, period, n));
		var taker = async(() -> hist(TAKER, s, period, n));
		var price = async(() -> marketService.candles(ExchangeType.BINANCE_FUTURES, s, period, null, null, n));
		long from = System.currentTimeMillis() - periodMs * n;
		var funding = async(() -> binance.publicList(FUNDING_HIST, Map.of("symbol", s, "startTime", from, "limit", 1000)));

		Map<String, Object> out = new LinkedHashMap<>();
		out.put("symbol", s);
		out.put("period", period);
		out.put("price", mapList(join(price), c -> point(c.openTime(), "close", c.close())));
		out.put("openInterest", rows(join(oi), r -> point(ts(r), "qty", bd(r.get("sumOpenInterest")),
				"value", bd(r.get("sumOpenInterestValue")))));
		out.put("topAccount", rows(join(topAcc), this::ratioPoint));
		out.put("topPosition", rows(join(topPos), this::ratioPoint));
		out.put("globalAccount", rows(join(global), this::ratioPoint));
		out.put("taker", rows(join(taker), r -> point(ts(r), "buyVol", bd(r.get("buyVol")),
				"sellVol", bd(r.get("sellVol")), "ratio", bd(r.get("buySellRatio")))));
		out.put("funding", rows(join(funding), r -> point(((Number) r.get("fundingTime")).longValue(),
				"ratePct", bd(r.get("fundingRate")).multiply(HUNDRED))));
		return out;
	}

	private Map<String, Object> ratioPoint(Map<String, Object> r) {
		return point(ts(r), "ratio", bd(r.get("longShortRatio")), "long", bd(r.get("longAccount")),
				"short", bd(r.get("shortAccount")));
	}

	// =====================================================================
	// 코인 비교표 (거래대금 상위 N)
	// =====================================================================

	public Map<String, Object> overview(int top) {
		int n = Math.max(5, Math.min(top, 50));
		return cache.get("overview:" + n, 180_000, () -> buildOverview(n));
	}

	private Map<String, Object> buildOverview(int n) {
		List<TickerView> coins = marketService.tickers(ExchangeType.BINANCE_FUTURES, "PERPETUAL", "USDT")
				.stream().limit(n).toList();
		Map<String, BigDecimal> fundingBySymbol = binance.publicList(PREMIUM, Map.of()).stream()
				.collect(Collectors.toMap(r -> String.valueOf(r.get("symbol")), r -> bd(r.get("lastFundingRate")),
						(a, b) -> a));

		List<CompletableFuture<Map<String, Object>>> futures = coins.stream().map(t -> CompletableFuture.supplyAsync(() -> {
			String s = t.symbol();
			Map<String, Object> row = new LinkedHashMap<>();
			row.put("symbol", s);
			row.put("baseAsset", t.baseAsset());
			row.put("lastPrice", t.lastPrice());
			row.put("pricePrecision", t.pricePrecision());
			row.put("priceChange24hPct", t.changePercent());
			row.put("quoteVolume24h", t.quoteVolume());
			BigDecimal rate = fundingBySymbol.get(s);
			row.put("fundingRatePct", rate != null ? rate.multiply(HUNDRED).setScale(4, RoundingMode.HALF_UP) : null);
			try {
				List<Map<String, Object>> oi = hist(OI_HIST, s, "1h", 25);
				row.put("oiValue", oi.isEmpty() ? null : bd(oi.get(oi.size() - 1).get("sumOpenInterestValue")).setScale(0, RoundingMode.HALF_UP));
				row.put("oiChange24hPct", changePct(oi, "sumOpenInterest"));
				row.put("topAccountRatio", ratioValue(last(hist(TOP_ACCOUNT, s, "5m", 1))));
				row.put("topPositionRatio", ratioValue(last(hist(TOP_POSITION, s, "5m", 1))));
				row.put("globalAccountRatio", ratioValue(last(hist(GLOBAL_ACCOUNT, s, "5m", 1))));
				Map<String, Object> tk = last(hist(TAKER, s, "5m", 1));
				row.put("takerRatio", tk != null ? bd(tk.get("buySellRatio")) : null);
			}
			catch (Exception e) {
				log.debug("비교표 {} 조회 실패: {}", s, e.getMessage());
			}
			return row;
		}, pool)).toList();

		Map<String, Object> out = new LinkedHashMap<>();
		out.put("time", Instant.now().toEpochMilli());
		out.put("rows", futures.stream().map(CompletableFuture::join).toList());
		return out;
	}

	// =====================================================================
	// helpers
	// =====================================================================

	private List<Map<String, Object>> hist(String path, String symbol, String period, int limit) {
		return binance.publicList(path, Map.of("symbol", symbol, "period", period, "limit", limit));
	}

	private Map<String, Integer> fundingIntervalHours() {
		return cache.get("fundingInfo", 3_600_000L, () -> {
			try {
				return binance.publicList(FUNDING_INFO, Map.of()).stream()
						.filter(r -> r.get("fundingIntervalHours") != null)
						.collect(Collectors.toMap(r -> String.valueOf(r.get("symbol")),
								r -> ((Number) r.get("fundingIntervalHours")).intValue(), (a, b) -> a));
			}
			catch (Exception e) {
				return Map.<String, Integer>of();
			}
		});
	}

	private String normalize(String symbol) {
		if (symbol == null || !symbol.matches("[A-Za-z0-9]{2,30}")) {
			throw new BusinessException(ErrorCode.VALIDATION_FAILED, "잘못된 심볼");
		}
		return symbol.toUpperCase();
	}

	private <T> CompletableFuture<T> async(Supplier<T> s) {
		return CompletableFuture.supplyAsync(s, pool);
	}

	/** 개별 항목 조회 실패가 전체 응답을 막지 않도록 null 로 대체 */
	private static <T> T join(CompletableFuture<T> f) {
		try {
			return f.join();
		}
		catch (Exception e) {
			log.debug("시장 데이터 조회 실패: {}", e.getMessage());
			return null;
		}
	}

	private static Map<String, Object> last(List<Map<String, Object>> list) {
		return list == null || list.isEmpty() ? null : list.get(list.size() - 1);
	}

	private static Map<String, Object> ratio(Map<String, Object> r) {
		Map<String, Object> m = new LinkedHashMap<>();
		if (r != null) {
			m.put("ratio", bd(r.get("longShortRatio")));
			m.put("longPct", bd(r.get("longAccount")) != null ? bd(r.get("longAccount")).multiply(HUNDRED).setScale(2, RoundingMode.HALF_UP) : null);
			m.put("shortPct", bd(r.get("shortAccount")) != null ? bd(r.get("shortAccount")).multiply(HUNDRED).setScale(2, RoundingMode.HALF_UP) : null);
			m.put("time", r.get("timestamp"));
		}
		return m;
	}

	private static BigDecimal ratioValue(Map<String, Object> r) {
		return r == null ? null : bd(r.get("longShortRatio"));
	}

	/** 첫 값 대비 마지막 값 변화율(%) */
	private static BigDecimal changePct(List<Map<String, Object>> list, String key) {
		if (list == null || list.size() < 2) {
			return null;
		}
		return pct(bd(list.get(0).get(key)), bd(list.get(list.size() - 1).get(key)));
	}

	private static BigDecimal pct(BigDecimal from, BigDecimal to) {
		if (from == null || to == null || from.signum() == 0) {
			return null;
		}
		return to.subtract(from).multiply(HUNDRED).divide(from, MathContext.DECIMAL64).setScale(3, RoundingMode.HALF_UP);
	}

	private static long ts(Map<String, Object> r) {
		Object t = r.get("timestamp") != null ? r.get("timestamp") : r.get("time");
		return ((Number) t).longValue();
	}

	private static Map<String, Object> point(long t, Object... kv) {
		Map<String, Object> m = new LinkedHashMap<>();
		m.put("t", t);
		for (int i = 0; i + 1 < kv.length; i += 2) {
			m.put((String) kv[i], kv[i + 1]);
		}
		return m;
	}

	private static <T> List<Map<String, Object>> mapList(List<T> list, java.util.function.Function<T, Map<String, Object>> f) {
		return list == null ? List.of() : list.stream().map(f).toList();
	}

	private static List<Map<String, Object>> rows(List<Map<String, Object>> list,
			java.util.function.Function<Map<String, Object>, Map<String, Object>> f) {
		if (list == null) {
			return List.of();
		}
		List<Map<String, Object>> out = new ArrayList<>(list.size());
		for (Map<String, Object> r : list) {
			try {
				out.add(f.apply(r));
			}
			catch (Exception e) {
				// 결측 행 무시
			}
		}
		return out;
	}

	private static BigDecimal bd(Object o) {
		if (o == null || String.valueOf(o).isBlank()) {
			return null;
		}
		try {
			return new BigDecimal(String.valueOf(o));
		}
		catch (NumberFormatException e) {
			return null;
		}
	}
}

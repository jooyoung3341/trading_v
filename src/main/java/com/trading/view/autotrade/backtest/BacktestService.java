package com.trading.view.autotrade.backtest;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Service;

import com.trading.view.autotrade.Json;
import com.trading.view.autotrade.engine.BacktestEngine;
import com.trading.view.autotrade.engine.BacktestEngine.EquityPoint;
import com.trading.view.autotrade.engine.BacktestEngine.Trade;
import com.trading.view.autotrade.engine.Bars;
import com.trading.view.autotrade.engine.RuleStrategy;
import com.trading.view.autotrade.strategy.StrategyService;
import com.trading.view.common.error.BusinessException;
import com.trading.view.common.error.ErrorCode;
import com.trading.view.exchange.ExchangeType;
import com.trading.view.exchange.binance.BinanceFuturesClient;
import com.trading.view.exchange.dto.ExCandle;
import com.trading.view.market.application.MarketService;

import jakarta.annotation.PreDestroy;

/**
 * 백테스트 작업 관리: 요청 검증 → 작업 저장(QUEUED) → 비동기 실행(RUNNING, 진행률) → 결과 저장(COMPLETED).
 * 과거 캔들/펀딩비는 Binance 공개 API 에서 페이지 단위로 받는다(요청당 1500봉).
 */
@Service
public class BacktestService {

	private static final Logger log = LoggerFactory.getLogger(BacktestService.class);

	public static final Map<String, Long> BAR_MS = Map.ofEntries(Map.entry("1m", 60_000L), Map.entry("3m", 180_000L),
			Map.entry("5m", 300_000L), Map.entry("15m", 900_000L), Map.entry("30m", 1_800_000L),
			Map.entry("1h", 3_600_000L), Map.entry("2h", 7_200_000L), Map.entry("4h", 14_400_000L),
			Map.entry("6h", 21_600_000L), Map.entry("12h", 43_200_000L), Map.entry("1d", 86_400_000L));
	private static final int MAX_BARS = 60_000;
	private static final int WARMUP_BARS = 300;
	private static final int MAX_COMBOS = 200;

	public record Request(Long strategyVersionId, String symbol, String interval, LocalDate from, LocalDate to,
			BigDecimal initialCapital, Integer leverage, BigDecimal takerFeePct, BigDecimal slippageBps,
			Boolean includeFunding, Map<String, Double> params, Map<String, Map<String, Double>> optimize) {
	}

	private final JdbcTemplate jdbc;
	private final Json json;
	private final StrategyService strategies;
	private final MarketService marketService;
	private final BinanceFuturesClient binance;
	private final ExecutorService jobs = Executors.newFixedThreadPool(2, daemon("backtest-job"));
	private final ExecutorService workers = Executors.newFixedThreadPool(4, daemon("backtest-opt"));
	private final Set<Long> cancelRequested = ConcurrentHashMap.newKeySet();

	public BacktestService(JdbcTemplate jdbc, Json json, StrategyService strategies, MarketService marketService,
			BinanceFuturesClient binance) {
		this.jdbc = jdbc;
		this.json = json;
		this.strategies = strategies;
		this.marketService = marketService;
		this.binance = binance;
	}

	@PreDestroy
	void shutdown() {
		jobs.shutdownNow();
		workers.shutdownNow();
	}

	/** 서버 재시작으로 끊긴 작업 정리 */
	@EventListener(ApplicationReadyEvent.class)
	public void failInterrupted() {
		jdbc.update("UPDATE backtest_job SET status = 'FAILED', error_message = '서버 재시작으로 중단됨', finished_at = now() WHERE status IN ('QUEUED','RUNNING')");
	}

	// ================================================================== 생성 / 실행

	public long create(Request r) {
		Map<String, Object> version = strategies.version(r.strategyVersionId());
		String symbol = r.symbol() == null ? "" : r.symbol().trim().toUpperCase();
		marketService.getSymbol(ExchangeType.BINANCE_FUTURES, symbol); // 존재 확인
		Long barMs = BAR_MS.get(r.interval());
		if (barMs == null) throw invalid("지원하지 않는 인터벌");
		if (r.from() == null || r.to() == null || !r.from().isBefore(r.to())) throw invalid("기간을 확인하세요 (시작일 < 종료일)");
		if (r.to().isAfter(LocalDate.now(ZoneOffset.UTC).plusDays(1))) throw invalid("종료일은 오늘 이후일 수 없습니다");
		long fromMs = r.from().atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli();
		long toMs = Math.min(r.to().plusDays(1).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli(), System.currentTimeMillis());
		if (toMs - fromMs > 3L * 366 * 86_400_000L) throw invalid("기간은 최대 3년입니다");
		long bars = (toMs - fromMs) / barMs;
		if (bars > MAX_BARS) {
			throw invalid("봉 수가 너무 많습니다 (" + bars + "봉, 최대 " + MAX_BARS + "). 기간을 줄이거나 인터벌을 늘리세요");
		}
		double capital = num(r.initialCapital(), 10_000);
		int leverage = r.leverage() == null ? 1 : r.leverage();
		if (capital < 100 || capital > 100_000_000) throw invalid("초기 자본은 100 ~ 100,000,000 USDT");
		if (leverage < 1 || leverage > 125) throw invalid("레버리지는 1 ~ 125");

		@SuppressWarnings("unchecked")
		List<Map<String, Object>> schema = (List<Map<String, Object>>) version.get("paramSchema");
		Map<String, Double> params = new LinkedHashMap<>(StrategyService.defaultParams(schema));
		if (r.params() != null) r.params().forEach((k, v) -> { if (params.containsKey(k) && v != null) params.put(k, v); });
		@SuppressWarnings("unchecked")
		Map<String, Object> def = (Map<String, Object>) version.get("definition");
		try {
			new RuleStrategy(def, params).validate();
		}
		catch (IllegalArgumentException e) {
			throw invalid(e.getMessage());
		}
		List<Map<String, Double>> combos = combos(params, r.optimize());
		if (combos.size() > MAX_COMBOS) throw invalid("최적화 조합이 너무 많습니다 (" + combos.size() + "개, 최대 " + MAX_COMBOS + ")");

		GeneratedKeyHolder key = new GeneratedKeyHolder();
		jdbc.update(c -> {
			var ps = c.prepareStatement("""
					INSERT INTO backtest_job (strategy_version_id, exchange, symbols, bar_interval, start_time, end_time,
					    params_json, optimize_json, initial_capital, leverage, margin_type, maker_fee_rate, taker_fee_rate,
					    slippage_bps, include_funding, status)
					VALUES (?, 'BINANCE_FUTURES', ?::text[], ?, ?, ?, ?::jsonb, ?::jsonb, ?, ?, 'ISOLATED', ?, ?, ?, ?, 'QUEUED')""",
					new String[] { "id" });
			ps.setLong(1, r.strategyVersionId());
			ps.setString(2, "{" + symbol + "}");
			ps.setString(3, r.interval());
			ps.setTimestamp(4, new Timestamp(fromMs));
			ps.setTimestamp(5, new Timestamp(toMs));
			ps.setString(6, json.write(params));
			ps.setString(7, r.optimize() == null || r.optimize().isEmpty() ? null : json.write(r.optimize()));
			ps.setBigDecimal(8, BigDecimal.valueOf(capital));
			ps.setInt(9, leverage);
			ps.setBigDecimal(10, BigDecimal.valueOf(num(r.takerFeePct(), 0.05) / 100 * 0.4)); // 참고용 maker(≈taker×0.4)
			ps.setBigDecimal(11, BigDecimal.valueOf(num(r.takerFeePct(), 0.05) / 100));
			ps.setBigDecimal(12, BigDecimal.valueOf(num(r.slippageBps(), 2)));
			ps.setBoolean(13, r.includeFunding() == null || r.includeFunding());
			return ps;
		}, key);
		long id = key.getKey().longValue();
		jobs.submit(() -> execute(id, def, params, combos, symbol, r.interval(), barMs, fromMs, toMs, capital, leverage,
				num(r.takerFeePct(), 0.05) / 100, num(r.slippageBps(), 2), r.includeFunding() == null || r.includeFunding()));
		return id;
	}

	private void execute(long id, Map<String, Object> def, Map<String, Double> params, List<Map<String, Double>> combos,
			String symbol, String interval, long barMs, long fromMs, long toMs, double capital, int leverage,
			double takerFee, double slippageBps, boolean includeFunding) {
		try {
			jdbc.update("UPDATE backtest_job SET status = 'RUNNING', started_at = now(), progress_pct = 0 WHERE id = ?", id);
			checkCancel(id);
			Bars bars = Bars.of(loadCandles(symbol, interval, fromMs - WARMUP_BARS * barMs, toMs, barMs, id));
			if (bars.size < 50) throw new IllegalStateException("캔들이 부족합니다 (상장 전 기간이거나 데이터 없음)");
			NavigableMap<Long, Double> funding = includeFunding ? loadFunding(symbol, fromMs, toMs) : new TreeMap<>();
			int start = 0;
			while (start < bars.size && bars.time[start] < fromMs) start++;
			if (start >= bars.size - 2) throw new IllegalStateException("선택한 기간에 캔들이 없습니다");

			BacktestEngine.Config cfg = new BacktestEngine.Config(capital, leverage, takerFee, slippageBps, includeFunding, barMs);
			boolean optimizing = combos.size() > 1;
			int mainWeight = optimizing ? 20 : 100;
			final int s0 = start;
			BacktestEngine.Result res = BacktestEngine.run(bars, s0, new RuleStrategy(def, params), cfg, funding,
					p -> progress(id, 10 + p * (mainWeight - 10) / 100));

			List<Map<String, Object>> opt = optimizing ? optimize(id, def, combos, bars, s0, cfg, funding, mainWeight) : List.of();
			save(id, res, opt, cfg, params);
			log.info("백테스트 #{} 완료: {} {} 거래 {}건", id, symbol, interval, res.trades().size());
		}
		catch (CancellationException e) {
			jdbc.update("UPDATE backtest_job SET status = 'CANCELED', finished_at = now() WHERE id = ?", id);
		}
		catch (Exception e) {
			log.warn("백테스트 #{} 실패: {}", id, e.getMessage());
			String msg = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
			jdbc.update("UPDATE backtest_job SET status = 'FAILED', error_message = ?, finished_at = now() WHERE id = ?",
					msg.length() > 1000 ? msg.substring(0, 1000) : msg, id);
		}
		finally {
			cancelRequested.remove(id);
		}
	}

	/** 파라미터 그리드 탐색 (병렬). 결과는 수익률 내림차순 */
	private List<Map<String, Object>> optimize(long id, Map<String, Object> def, List<Map<String, Double>> combos, Bars bars,
			int start, BacktestEngine.Config cfg, NavigableMap<Long, Double> funding, int baseProgress) {
		var done = new java.util.concurrent.atomic.AtomicInteger();
		List<CompletableFuture<Map<String, Object>>> fs = combos.stream().map(c -> CompletableFuture.supplyAsync(() -> {
			if (cancelRequested.contains(id)) throw new CancellationException();
			BacktestEngine.Result r = BacktestEngine.run(bars, start, new RuleStrategy(def, c), cfg, funding, null);
			progress(id, baseProgress + done.incrementAndGet() * (99 - baseProgress) / combos.size());
			Map<String, Object> m = new LinkedHashMap<>();
			m.put("params", c);
			for (String k : List.of("totalReturnPct", "maxDrawdownPct", "sharpe", "winRatePct", "profitFactor", "tradeCount", "liquidations")) {
				m.put(k, clean(r.metrics().get(k)));
			}
			return m;
		}, workers)).toList();
		List<Map<String, Object>> out = new ArrayList<>();
		for (var f : fs) {
			try {
				out.add(f.join());
			}
			catch (java.util.concurrent.CompletionException e) {
				if (e.getCause() instanceof CancellationException ce) throw ce;
				throw e;
			}
		}
		out.sort(Comparator.comparingDouble((Map<String, Object> m) -> m.get("totalReturnPct") instanceof Number n ? n.doubleValue() : -1e18).reversed());
		return out;
	}

	private void save(long id, BacktestEngine.Result res, List<Map<String, Object>> opt, BacktestEngine.Config cfg,
			Map<String, Double> params) {
		jdbc.update("DELETE FROM backtest_trade WHERE job_id = ?", id);
		jdbc.update("DELETE FROM backtest_equity_point WHERE job_id = ?", id);
		List<Trade> trades = res.trades();
		jdbc.batchUpdate("""
				INSERT INTO backtest_trade (job_id, seq, symbol, direction, entry_time, entry_price, exit_time, exit_price,
				    quantity, commission, funding_fee, net_pnl, return_pct, exit_reason, mae_pct, mfe_pct)
				VALUES (?, ?, (SELECT symbols[1] FROM backtest_job WHERE id = ?), ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""",
				trades, 500, (ps, t) -> {
					ps.setLong(1, id);
					ps.setInt(2, t.seq());
					ps.setLong(3, id);
					ps.setString(4, t.dir().name());
					ps.setTimestamp(5, new Timestamp(t.entryTime()));
					ps.setBigDecimal(6, bd(t.entryPrice()));
					ps.setTimestamp(7, new Timestamp(t.exitTime()));
					ps.setBigDecimal(8, bd(t.exitPrice()));
					ps.setBigDecimal(9, bd(t.qty()));
					ps.setBigDecimal(10, bd(t.fee()));
					ps.setBigDecimal(11, bd(t.funding()));
					ps.setBigDecimal(12, bd(t.netPnl()));
					ps.setBigDecimal(13, bdScale(t.returnPct(), 6, 999_999));
					ps.setString(14, t.exitReason());
					ps.setBigDecimal(15, bdScale(t.maePct(), 6, 999_999));
					ps.setBigDecimal(16, bdScale(t.mfePct(), 6, 999_999));
				});
		List<EquityPoint> eq = BacktestEngine.downsample(res.equity(), 2000);
		jdbc.batchUpdate("INSERT INTO backtest_equity_point (job_id, point_time, equity, drawdown_pct, benchmark) VALUES (?, ?, ?, ?, ?) ON CONFLICT DO NOTHING",
				eq, 1000, (ps, p) -> {
					ps.setLong(1, id);
					ps.setTimestamp(2, new Timestamp(p.time()));
					ps.setBigDecimal(3, bd(p.equity()));
					ps.setBigDecimal(4, bdScale(p.drawdownPct(), 6, 999_999));
					ps.setBigDecimal(5, bd(p.benchmark()));
				});

		Map<String, Object> result = new LinkedHashMap<>();
		Map<String, Object> metrics = new LinkedHashMap<>();
		res.metrics().forEach((k, v) -> metrics.put(k, clean(v)));
		result.put("metrics", metrics);
		result.put("monthlyReturns", res.monthlyReturns());
		result.put("optimization", opt);
		result.put("priceSeries", eq.stream().map(p -> List.of(p.time(), p.price())).toList());
		result.put("params", params);
		Object ret = metrics.get("totalReturnPct"), mdd = metrics.get("maxDrawdownPct"), sharpe = metrics.get("sharpe");
		jdbc.update("""
				UPDATE backtest_job SET status = 'COMPLETED', progress_pct = 100, result_json = ?::jsonb,
				    total_return_pct = ?, max_drawdown_pct = ?, sharpe = ?, trade_count = ?, finished_at = now()
				 WHERE id = ?""",
				json.write(result), bdScale(ret, 4, 99_999_999), bdScale(mdd, 4, 99_999_999), bdScale(sharpe, 4, 999_999),
				trades.size(), id);
	}

	// ================================================================== 데이터 로드

	private List<ExCandle> loadCandles(String symbol, String interval, long fromMs, long toMs, long barMs, long jobId) {
		List<ExCandle> out = new ArrayList<>();
		long cursor = fromMs;
		long total = Math.max(1, (toMs - fromMs) / barMs);
		while (cursor < toMs) {
			checkCancel(jobId);
			List<ExCandle> page = marketService.candles(ExchangeType.BINANCE_FUTURES, symbol, interval,
					Instant.ofEpochMilli(cursor), Instant.ofEpochMilli(toMs - 1), 1500);
			if (page.isEmpty()) {
				if (out.isEmpty() && cursor < toMs - 1500 * barMs) { cursor += 1500 * barMs; continue; } // 상장 전 구간 건너뜀
				break;
			}
			for (ExCandle c : page) {
				if (c.openTime() + barMs <= System.currentTimeMillis() && (out.isEmpty() || c.openTime() > out.get(out.size() - 1).openTime())) {
					out.add(c); // 미완성(진행 중) 봉 제외
				}
			}
			cursor = page.get(page.size() - 1).openTime() + barMs;
			progress(jobId, (int) Math.min(10, out.size() * 10L / total));
		}
		return out;
	}

	private NavigableMap<Long, Double> loadFunding(String symbol, long fromMs, long toMs) {
		NavigableMap<Long, Double> m = new TreeMap<>();
		long cursor = fromMs;
		for (int guard = 0; guard < 50 && cursor < toMs; guard++) {
			List<Map<String, Object>> page = binance.publicList("/fapi/v1/fundingRate",
					Map.of("symbol", symbol, "startTime", cursor, "endTime", toMs, "limit", 1000));
			if (page.isEmpty()) break;
			for (Map<String, Object> r : page) {
				long t = ((Number) r.get("fundingTime")).longValue();
				m.put(t, Double.parseDouble(String.valueOf(r.get("fundingRate"))));
			}
			cursor = m.lastKey() + 1;
			if (page.size() < 1000) break;
		}
		return m;
	}

	// ================================================================== 조회 / 취소 / 삭제

	public List<Map<String, Object>> list(Long strategyId) {
		String where = strategyId == null ? "" : " AND v.strategy_id = " + strategyId;
		return jdbc.query("""
				SELECT j.id, j.symbols[1] AS symbol, j.bar_interval, j.start_time, j.end_time, j.status, j.progress_pct,
				       j.total_return_pct, j.max_drawdown_pct, j.sharpe, j.trade_count, j.leverage, j.created_at,
				       j.optimize_json IS NOT NULL AS optimized, v.version, s.name AS strategy_name, s.id AS strategy_id
				  FROM backtest_job j JOIN strategy_version v ON v.id = j.strategy_version_id JOIN strategy s ON s.id = v.strategy_id
				 WHERE j.parent_job_id IS NULL""" + where + " ORDER BY j.id DESC LIMIT 200", (rs, i) -> {
			Map<String, Object> m = new LinkedHashMap<>();
			m.put("id", rs.getLong("id"));
			m.put("strategyId", rs.getLong("strategy_id"));
			m.put("strategyName", rs.getString("strategy_name"));
			m.put("version", rs.getInt("version"));
			m.put("symbol", rs.getString("symbol"));
			m.put("interval", rs.getString("bar_interval"));
			m.put("from", rs.getTimestamp("start_time").toInstant());
			m.put("to", rs.getTimestamp("end_time").toInstant());
			m.put("status", rs.getString("status"));
			m.put("progress", rs.getInt("progress_pct"));
			m.put("totalReturnPct", rs.getBigDecimal("total_return_pct"));
			m.put("maxDrawdownPct", rs.getBigDecimal("max_drawdown_pct"));
			m.put("sharpe", rs.getBigDecimal("sharpe"));
			m.put("tradeCount", rs.getObject("trade_count"));
			m.put("leverage", rs.getInt("leverage"));
			m.put("optimized", rs.getBoolean("optimized"));
			m.put("createdAt", rs.getTimestamp("created_at").toInstant());
			return m;
		});
	}

	public Map<String, Object> get(long id) {
		Map<String, Object> m = jdbc.query("""
				SELECT j.*, j.symbols[1] AS symbol, v.version, v.id AS version_id, s.name AS strategy_name, s.id AS strategy_id
				  FROM backtest_job j JOIN strategy_version v ON v.id = j.strategy_version_id JOIN strategy s ON s.id = v.strategy_id
				 WHERE j.id = ?""", rs -> {
			if (!rs.next()) return null;
			Map<String, Object> r = new LinkedHashMap<>();
			r.put("id", rs.getLong("id"));
			r.put("strategyId", rs.getLong("strategy_id"));
			r.put("strategyName", rs.getString("strategy_name"));
			r.put("strategyVersionId", rs.getLong("version_id"));
			r.put("version", rs.getInt("version"));
			r.put("symbol", rs.getString("symbol"));
			r.put("interval", rs.getString("bar_interval"));
			r.put("from", rs.getTimestamp("start_time").toInstant());
			r.put("to", rs.getTimestamp("end_time").toInstant());
			r.put("initialCapital", rs.getBigDecimal("initial_capital"));
			r.put("leverage", rs.getInt("leverage"));
			r.put("takerFeePct", rs.getBigDecimal("taker_fee_rate").multiply(BigDecimal.valueOf(100)));
			r.put("slippageBps", rs.getBigDecimal("slippage_bps"));
			r.put("includeFunding", rs.getBoolean("include_funding"));
			r.put("params", json.map(rs.getString("params_json")));
			r.put("optimize", json.map(rs.getString("optimize_json")));
			r.put("status", rs.getString("status"));
			r.put("progress", rs.getInt("progress_pct"));
			r.put("error", rs.getString("error_message"));
			r.put("result", json.map(rs.getString("result_json")));
			r.put("createdAt", rs.getTimestamp("created_at").toInstant());
			r.put("startedAt", rs.getTimestamp("started_at") == null ? null : rs.getTimestamp("started_at").toInstant());
			r.put("finishedAt", rs.getTimestamp("finished_at") == null ? null : rs.getTimestamp("finished_at").toInstant());
			return r;
		}, id);
		if (m == null) throw new BusinessException(ErrorCode.NOT_FOUND, "백테스트를 찾을 수 없습니다");
		return m;
	}

	public List<Map<String, Object>> trades(long id) {
		return jdbc.query("SELECT * FROM backtest_trade WHERE job_id = ? ORDER BY seq", (rs, i) -> {
			Map<String, Object> m = new LinkedHashMap<>();
			m.put("seq", rs.getInt("seq"));
			m.put("direction", rs.getString("direction"));
			m.put("entryTime", rs.getTimestamp("entry_time").toInstant().toEpochMilli());
			m.put("entryPrice", rs.getBigDecimal("entry_price"));
			m.put("exitTime", rs.getTimestamp("exit_time").toInstant().toEpochMilli());
			m.put("exitPrice", rs.getBigDecimal("exit_price"));
			m.put("quantity", rs.getBigDecimal("quantity"));
			m.put("fee", rs.getBigDecimal("commission"));
			m.put("funding", rs.getBigDecimal("funding_fee"));
			m.put("netPnl", rs.getBigDecimal("net_pnl"));
			m.put("returnPct", rs.getBigDecimal("return_pct"));
			m.put("exitReason", rs.getString("exit_reason"));
			m.put("maePct", rs.getBigDecimal("mae_pct"));
			m.put("mfePct", rs.getBigDecimal("mfe_pct"));
			return m;
		}, id);
	}

	public List<Map<String, Object>> equity(long id) {
		return jdbc.query("SELECT * FROM backtest_equity_point WHERE job_id = ? ORDER BY point_time", (rs, i) -> {
			Map<String, Object> m = new LinkedHashMap<>();
			m.put("t", rs.getTimestamp("point_time").toInstant().toEpochMilli());
			m.put("equity", rs.getBigDecimal("equity"));
			m.put("dd", rs.getBigDecimal("drawdown_pct"));
			m.put("bench", rs.getBigDecimal("benchmark"));
			return m;
		}, id);
	}

	public void cancel(long id) {
		cancelRequested.add(id);
		jdbc.update("UPDATE backtest_job SET status = 'CANCELED', finished_at = now() WHERE id = ? AND status = 'QUEUED'", id);
	}

	public void delete(long id) {
		cancel(id);
		jdbc.update("DELETE FROM backtest_job WHERE id = ? AND status <> 'RUNNING'", id);
	}

	// ================================================================== helpers

	/** 최적화 조합 생성: 지정된 파라미터만 from~to(step) 범위, 나머지는 기본값 */
	static List<Map<String, Double>> combos(Map<String, Double> base, Map<String, Map<String, Double>> optimize) {
		List<Map<String, Double>> out = new ArrayList<>();
		out.add(new LinkedHashMap<>(base));
		if (optimize == null || optimize.isEmpty()) return out;
		for (Map.Entry<String, Map<String, Double>> e : optimize.entrySet()) {
			if (!base.containsKey(e.getKey())) continue;
			Double from = e.getValue().get("from"), to = e.getValue().get("to"), step = e.getValue().get("step");
			if (from == null || to == null || step == null || step <= 0 || to < from) {
				throw invalid("최적화 범위를 확인하세요: " + e.getKey());
			}
			List<Map<String, Double>> next = new ArrayList<>();
			for (Map<String, Double> c : out) {
				for (double v = from; v <= to + 1e-9; v += step) {
					Map<String, Double> m = new LinkedHashMap<>(c);
					m.put(e.getKey(), Math.round(v * 1e6) / 1e6);
					next.add(m);
					if (next.size() > MAX_COMBOS * 10) throw invalid("최적화 조합이 너무 많습니다");
				}
			}
			out = next;
		}
		return out;
	}

	private void progress(long id, int pct) {
		checkCancel(id);
		jdbc.update("UPDATE backtest_job SET progress_pct = ? WHERE id = ? AND progress_pct < ?", Math.min(99, pct), id, Math.min(99, pct));
	}

	private void checkCancel(long id) {
		if (cancelRequested.contains(id)) throw new CancellationException();
	}

	private static Object clean(Object v) {
		return v instanceof Double d && (d.isNaN() || d.isInfinite()) ? null : v;
	}

	private static BigDecimal bd(double v) {
		return Double.isFinite(v) ? BigDecimal.valueOf(v) : null;
	}

	private static BigDecimal bdScale(Object v, int scale, double max) {
		if (!(v instanceof Number n) || !Double.isFinite(n.doubleValue())) return null;
		double d = Math.max(-max, Math.min(max, n.doubleValue()));
		return BigDecimal.valueOf(d).setScale(scale, java.math.RoundingMode.HALF_UP);
	}

	private static double num(BigDecimal v, double def) {
		return v == null ? def : v.doubleValue();
	}

	private static BusinessException invalid(String msg) {
		return new BusinessException(ErrorCode.VALIDATION_FAILED, msg);
	}

	private static java.util.concurrent.ThreadFactory daemon(String name) {
		return r -> {
			Thread t = new Thread(r, name);
			t.setDaemon(true);
			return t;
		};
	}
}

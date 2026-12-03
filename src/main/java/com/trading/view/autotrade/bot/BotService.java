package com.trading.view.autotrade.bot;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.trading.view.autotrade.Json;
import com.trading.view.autotrade.backtest.BacktestService;
import com.trading.view.autotrade.engine.RuleStrategy;
import com.trading.view.autotrade.strategy.StrategyService;
import com.trading.view.common.error.BusinessException;
import com.trading.view.common.error.ErrorCode;
import com.trading.view.exchange.ExchangeType;
import com.trading.view.market.application.MarketService;

/** 봇 설정·이력 저장소 + 조회 */
@Service
public class BotService {

	public record CreateRequest(String name, Long strategyVersionId, Map<String, Double> params, String symbol,
			String interval, String mode, Long accountId, BigDecimal allocatedCapital, Integer leverage,
			String marginType, BigDecimal dailyLossLimit, Long sourceBacktestId) {
	}

	/** 실행에 필요한 봇 설정 */
	public record Config(long id, String name, long accountId, String accountEnv, long strategyVersionId,
			Map<String, Object> definition, Map<String, Double> params, String symbol, String interval, String mode,
			double allocatedCapital, int leverage, String marginType, Double dailyLossLimit, Double paperEquity,
			Map<String, Object> position, String status) {
	}

	private final JdbcTemplate jdbc;
	private final Json json;
	private final StrategyService strategies;
	private final MarketService marketService;

	public BotService(JdbcTemplate jdbc, Json json, StrategyService strategies, MarketService marketService) {
		this.jdbc = jdbc;
		this.json = json;
		this.strategies = strategies;
		this.marketService = marketService;
	}

	// ================================================================== 생성 / 삭제

	@Transactional
	public long create(CreateRequest r) {
		if (r.name() == null || r.name().isBlank() || r.name().length() > 50) throw invalid("봇 이름은 1~50자");
		Map<String, Object> version = strategies.version(r.strategyVersionId());
		String symbol = r.symbol() == null ? "" : r.symbol().trim().toUpperCase();
		marketService.getSymbol(ExchangeType.BINANCE_FUTURES, symbol);
		if (!BacktestService.BAR_MS.containsKey(r.interval())) throw invalid("지원하지 않는 인터벌");
		String mode = "LIVE".equals(r.mode()) ? "LIVE" : "PAPER";
		double capital = r.allocatedCapital() == null ? 1000 : r.allocatedCapital().doubleValue();
		int leverage = r.leverage() == null ? 1 : r.leverage();
		if (capital < 10 || capital > 100_000_000) throw invalid("할당 자본은 10 ~ 100,000,000 USDT");
		if (leverage < 1 || leverage > 125) throw invalid("레버리지는 1 ~ 125");
		String marginType = "CROSS".equals(r.marginType()) ? "CROSS" : "ISOLATED";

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

		long accountId;
		if ("PAPER".equals(mode)) {
			accountId = paperAccountId();
		} else {
			if (r.accountId() == null) throw invalid("실거래 봇은 거래소 계정을 선택해야 합니다");
			String env = jdbc.query("SELECT environment FROM exchange_account WHERE id = ? AND status = 'ACTIVE'",
					rs -> rs.next() ? rs.getString(1) : null, r.accountId());
			if (env == null) throw invalid("사용할 수 없는 거래소 계정입니다");
			if (!"TESTNET".equals(env)) {
				throw invalid("실거래 봇은 현재 테스트넷 계정에서만 실행할 수 있습니다 (메인넷은 검증 후 지원 예정)");
			}
			accountId = r.accountId();
		}

		GeneratedKeyHolder key = new GeneratedKeyHolder();
		jdbc.update(c -> {
			var ps = c.prepareStatement("""
					INSERT INTO bot (account_id, strategy_version_id, name, symbol, bar_interval, mode, params_json,
					    allocated_capital, leverage, margin_type, daily_loss_limit, status, source_backtest_id, paper_equity)
					VALUES (?, ?, ?, ?, ?, ?, ?::jsonb, ?, ?, ?, ?, 'STOPPED', ?, ?)""", new String[] { "id" });
			ps.setLong(1, accountId);
			ps.setLong(2, r.strategyVersionId());
			ps.setString(3, r.name().trim());
			ps.setString(4, symbol);
			ps.setString(5, r.interval());
			ps.setString(6, mode);
			ps.setString(7, json.write(params));
			ps.setBigDecimal(8, BigDecimal.valueOf(capital));
			ps.setInt(9, leverage);
			ps.setString(10, marginType);
			ps.setBigDecimal(11, r.dailyLossLimit());
			ps.setObject(12, r.sourceBacktestId());
			ps.setBigDecimal(13, BigDecimal.valueOf(capital));
			return ps;
		}, key);
		return key.getKey().longValue();
	}

	/** 봇 전용 가상 계좌 (없으면 생성) */
	private long paperAccountId() {
		Long id = jdbc.query("SELECT id FROM exchange_account WHERE environment = 'PAPER' AND status = 'ACTIVE' ORDER BY id LIMIT 1",
				rs -> rs.next() ? rs.getLong(1) : null);
		if (id != null) return id;
		GeneratedKeyHolder key = new GeneratedKeyHolder();
		jdbc.update(c -> {
			var ps = c.prepareStatement("""
					INSERT INTO exchange_account (alias, exchange, environment, paper_initial_balance, status)
					VALUES ('PAPER (봇 모의계좌)', 'BINANCE_FUTURES', 'PAPER', 100000, 'ACTIVE')""", new String[] { "id" });
			return ps;
		}, key);
		return key.getKey().longValue();
	}

	public void markDeleted(long id) {
		int n = jdbc.update("UPDATE bot SET deleted = true, updated_at = now() WHERE id = ? AND status IN ('STOPPED','ERROR')", id);
		if (n == 0) throw new BusinessException(ErrorCode.INVALID_STATE, "정지된 봇만 삭제할 수 있습니다");
	}

	// ================================================================== 실행 상태 저장 (BotRunner 용)

	public Config config(long id) {
		Config c = jdbc.query("""
				SELECT b.*, a.environment AS account_env, v.definition_json
				  FROM bot b JOIN exchange_account a ON a.id = b.account_id JOIN strategy_version v ON v.id = b.strategy_version_id
				 WHERE b.id = ? AND NOT b.deleted""", rs -> {
			if (!rs.next()) return null;
			Map<String, Object> pj = json.map(rs.getString("params_json"));
			Map<String, Double> params = new LinkedHashMap<>();
			if (pj != null) pj.forEach((k, v) -> params.put(k, ((Number) v).doubleValue()));
			BigDecimal limit = rs.getBigDecimal("daily_loss_limit");
			BigDecimal pe = rs.getBigDecimal("paper_equity");
			return new Config(rs.getLong("id"), rs.getString("name"), rs.getLong("account_id"), rs.getString("account_env"),
					rs.getLong("strategy_version_id"), json.map(rs.getString("definition_json")), params,
					rs.getString("symbol"), rs.getString("bar_interval"), rs.getString("mode"),
					rs.getBigDecimal("allocated_capital").doubleValue(), rs.getInt("leverage"), rs.getString("margin_type"),
					limit == null ? null : limit.doubleValue(), pe == null ? null : pe.doubleValue(),
					json.map(rs.getString("position_json")), rs.getString("status"));
		}, id);
		if (c == null) throw new BusinessException(ErrorCode.NOT_FOUND, "봇을 찾을 수 없습니다");
		return c;
	}

	public void setStatus(long id, String status, String message) {
		jdbc.update("""
				UPDATE bot SET status = ?, status_message = ?, updated_at = now(),
				    started_at = CASE WHEN ? = 'RUNNING' THEN now() ELSE started_at END,
				    stopped_at = CASE WHEN ? IN ('STOPPED','ERROR') THEN now() ELSE stopped_at END,
				    consecutive_errors = CASE WHEN ? = 'RUNNING' THEN 0 ELSE consecutive_errors END
				 WHERE id = ?""", status, message, status, status, status, id);
	}

	public List<Long> idsWithStatus(String status) {
		return jdbc.queryForList("SELECT id FROM bot WHERE status = ? AND NOT deleted", Long.class, status);
	}

	public void saveState(long id, double paperEquity, Map<String, Object> position) {
		jdbc.update("UPDATE bot SET paper_equity = ?, position_json = ?::jsonb, updated_at = now() WHERE id = ?",
				BigDecimal.valueOf(paperEquity), position == null ? null : json.write(position), id);
	}

	public void touchEvaluated(long id) {
		jdbc.update("UPDATE bot SET last_signal_at = now(), consecutive_errors = 0 WHERE id = ?", id);
	}

	/** @return 누적 연속 오류 수 */
	public int recordError(long id, String message) {
		jdbc.update("UPDATE bot SET consecutive_errors = consecutive_errors + 1, status_message = ? WHERE id = ?",
				message == null ? null : message.length() > 500 ? message.substring(0, 500) : message, id);
		return jdbc.queryForObject("SELECT consecutive_errors FROM bot WHERE id = ?", Integer.class, id);
	}

	public void log(long botId, String level, String message) {
		jdbc.update("INSERT INTO bot_log (bot_id, level, message) VALUES (?, ?, ?)", botId, level,
				message.length() > 2000 ? message.substring(0, 2000) : message);
	}

	public void signal(long botId, long candleTime, String type, Double price, Double sl, Double tp, Double qty,
			String result, String message) {
		jdbc.update("""
				INSERT INTO bot_signal (bot_id, candle_time, signal_type, price, stop_loss, take_profit, quantity, action_result, result_message)
				VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)""", botId, new Timestamp(candleTime), type, bd(price), bd(sl), bd(tp), bd(qty),
				result, message);
	}

	public void roundTrip(long botId, long accountId, String symbol, String dir, double qty, double entry, double exit,
			double fee, int leverage, String reason, long openedAt, long closedAt) {
		double gross = ("LONG".equals(dir) ? exit - entry : entry - exit) * qty;
		double net = gross - fee;
		double margin = entry * qty / Math.max(1, leverage);
		jdbc.update("""
				INSERT INTO round_trip (account_id, symbol, direction, max_quantity, avg_entry_price, avg_exit_price, gross_pnl,
				    commission, funding_fee, net_pnl, return_pct, max_leverage, exit_reason, source, bot_id, opened_at, closed_at, holding_seconds)
				VALUES (?, ?, ?, ?, ?, ?, ?, ?, 0, ?, ?, ?, ?, 'BOT', ?, ?, ?, ?)""",
				accountId, symbol, dir, bd(qty), bd(entry), bd(exit), bd(gross), bd(-fee), bd(net),
				BigDecimal.valueOf(margin > 0 ? net / margin * 100 : 0).setScale(6, java.math.RoundingMode.HALF_UP),
				leverage, reason, botId, new Timestamp(openedAt), new Timestamp(closedAt), Math.max(0, (closedAt - openedAt) / 1000));
	}

	/** 오늘(UTC) 실현 손익 */
	public double todayPnl(long botId) {
		BigDecimal v = jdbc.queryForObject("SELECT coalesce(sum(net_pnl), 0) FROM round_trip WHERE bot_id = ? AND closed_at >= ?",
				BigDecimal.class, botId, new Timestamp(LocalDate.now(ZoneOffset.UTC).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()));
		return v == null ? 0 : v.doubleValue();
	}

	// ================================================================== 조회 (화면)

	public List<Map<String, Object>> list() {
		return jdbc.query(baseSelect() + " WHERE NOT b.deleted ORDER BY b.id DESC", (rs, i) -> botRow(rs));
	}

	public Map<String, Object> detail(long id) {
		Map<String, Object> m = jdbc.query(baseSelect() + " WHERE b.id = ? AND NOT b.deleted", rs -> rs.next() ? botRow(rs) : null, id);
		if (m == null) throw new BusinessException(ErrorCode.NOT_FOUND, "봇을 찾을 수 없습니다");
		return m;
	}

	private String baseSelect() {
		return """
				SELECT b.*, s.name AS strategy_name, v.version, s.id AS strategy_id, a.alias AS account_alias, a.environment AS account_env,
				       coalesce(t.cnt, 0) AS trade_count, coalesce(t.wins, 0) AS wins, coalesce(t.net, 0) AS total_pnl,
				       coalesce(t.today, 0) AS today_pnl
				  FROM bot b
				  JOIN strategy_version v ON v.id = b.strategy_version_id
				  JOIN strategy s ON s.id = v.strategy_id
				  JOIN exchange_account a ON a.id = b.account_id
				  LEFT JOIN LATERAL (
				       SELECT count(*) AS cnt, count(*) FILTER (WHERE net_pnl > 0) AS wins, sum(net_pnl) AS net,
				              sum(net_pnl) FILTER (WHERE closed_at >= date_trunc('day', now() AT TIME ZONE 'UTC') AT TIME ZONE 'UTC') AS today
				         FROM round_trip r WHERE r.bot_id = b.id) t ON true
				""";
	}

	private Map<String, Object> botRow(ResultSet rs) throws SQLException {
		Map<String, Object> m = new LinkedHashMap<>();
		m.put("id", rs.getLong("id"));
		m.put("name", rs.getString("name"));
		m.put("strategyId", rs.getLong("strategy_id"));
		m.put("strategyName", rs.getString("strategy_name"));
		m.put("strategyVersionId", rs.getLong("strategy_version_id"));
		m.put("version", rs.getInt("version"));
		m.put("symbol", rs.getString("symbol"));
		m.put("interval", rs.getString("bar_interval"));
		m.put("mode", rs.getString("mode"));
		m.put("accountAlias", rs.getString("account_alias"));
		m.put("accountEnv", rs.getString("account_env"));
		m.put("params", json.map(rs.getString("params_json")));
		m.put("allocatedCapital", rs.getBigDecimal("allocated_capital"));
		m.put("leverage", rs.getInt("leverage"));
		m.put("marginType", rs.getString("margin_type"));
		m.put("dailyLossLimit", rs.getBigDecimal("daily_loss_limit"));
		m.put("status", rs.getString("status"));
		m.put("statusMessage", rs.getString("status_message"));
		m.put("paperEquity", rs.getBigDecimal("paper_equity"));
		m.put("position", json.map(rs.getString("position_json")));
		m.put("tradeCount", rs.getInt("trade_count"));
		m.put("winCount", rs.getInt("wins"));
		m.put("totalPnl", rs.getBigDecimal("total_pnl"));
		m.put("todayPnl", rs.getBigDecimal("today_pnl"));
		m.put("startedAt", ts(rs, "started_at"));
		m.put("lastEvaluatedAt", ts(rs, "last_signal_at"));
		m.put("createdAt", ts(rs, "created_at"));
		return m;
	}

	public List<Map<String, Object>> signals(long botId, int limit) {
		return jdbc.query("SELECT * FROM bot_signal WHERE bot_id = ? ORDER BY id DESC LIMIT ?", (rs, i) -> {
			Map<String, Object> m = new LinkedHashMap<>();
			m.put("t", rs.getTimestamp("candle_time").toInstant().toEpochMilli());
			m.put("type", rs.getString("signal_type"));
			m.put("price", rs.getBigDecimal("price"));
			m.put("stopLoss", rs.getBigDecimal("stop_loss"));
			m.put("takeProfit", rs.getBigDecimal("take_profit"));
			m.put("quantity", rs.getBigDecimal("quantity"));
			m.put("result", rs.getString("action_result"));
			m.put("message", rs.getString("result_message"));
			m.put("createdAt", rs.getTimestamp("created_at").toInstant());
			return m;
		}, botId, limit);
	}

	public List<Map<String, Object>> logs(long botId, int limit) {
		return jdbc.query("SELECT * FROM bot_log WHERE bot_id = ? ORDER BY id DESC LIMIT ?", (rs, i) -> Map.of(
				"level", rs.getString("level"), "message", rs.getString("message"),
				"createdAt", rs.getTimestamp("created_at").toInstant()), botId, limit);
	}

	public List<Map<String, Object>> trades(long botId) {
		return jdbc.query("SELECT * FROM round_trip WHERE bot_id = ? ORDER BY closed_at", (rs, i) -> {
			Map<String, Object> m = new LinkedHashMap<>();
			m.put("direction", rs.getString("direction"));
			m.put("quantity", rs.getBigDecimal("max_quantity"));
			m.put("entryPrice", rs.getBigDecimal("avg_entry_price"));
			m.put("exitPrice", rs.getBigDecimal("avg_exit_price"));
			m.put("netPnl", rs.getBigDecimal("net_pnl"));
			m.put("fee", rs.getBigDecimal("commission"));
			m.put("returnPct", rs.getBigDecimal("return_pct"));
			m.put("exitReason", rs.getString("exit_reason"));
			m.put("openedAt", rs.getTimestamp("opened_at").toInstant().toEpochMilli());
			m.put("closedAt", rs.getTimestamp("closed_at").toInstant().toEpochMilli());
			return m;
		}, botId);
	}

	/** 실거래 봇용 거래소 계정 (테스트넷만) */
	public List<Map<String, Object>> liveAccounts() {
		return jdbc.query("SELECT id, alias, environment FROM exchange_account WHERE status = 'ACTIVE' AND environment = 'TESTNET' ORDER BY id",
				(rs, i) -> Map.of("id", rs.getLong("id"), "alias", rs.getString("alias"), "environment", rs.getString("environment")));
	}

	private static Instant ts(ResultSet rs, String col) throws SQLException {
		Timestamp t = rs.getTimestamp(col);
		return t == null ? null : t.toInstant();
	}

	private static BigDecimal bd(Double v) {
		return v == null || !Double.isFinite(v) ? null : BigDecimal.valueOf(v);
	}

	private static BusinessException invalid(String msg) {
		return new BusinessException(ErrorCode.VALIDATION_FAILED, msg);
	}
}

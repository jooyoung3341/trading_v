package com.trading.view.autotrade.strategy;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.trading.view.autotrade.Json;
import com.trading.view.autotrade.engine.Bars;
import com.trading.view.autotrade.engine.RuleStrategy;
import com.trading.view.autotrade.engine.RuleStrategy.Dir;
import com.trading.view.common.error.BusinessException;
import com.trading.view.common.error.ErrorCode;
import com.trading.view.exchange.ExchangeType;
import com.trading.view.market.application.MarketService;

/**
 * 전략(조건식) 저장/조회. 수정하면 새 버전이 생기고 이전 버전은 그대로 남는다
 * (백테스트·봇은 특정 버전을 참조하므로 결과 재현 가능).
 */
@Service
public class StrategyService {

	public static final Set<String> INTERVALS = Set.of("1m", "3m", "5m", "15m", "30m", "1h", "2h", "4h", "6h", "12h", "1d");

	private final JdbcTemplate jdbc;
	private final Json json;
	private final MarketService marketService;

	public StrategyService(JdbcTemplate jdbc, Json json, MarketService marketService) {
		this.jdbc = jdbc;
		this.json = json;
		this.marketService = marketService;
	}

	public record StrategyInput(String name, String description, String defaultInterval,
			List<Map<String, Object>> paramSchema, Map<String, Object> definition, String changeNote) {
	}

	// ------------------------------------------------------------------ 조회

	public List<Map<String, Object>> list() {
		return jdbc.query("""
				SELECT s.id, s.name, s.description, s.default_interval, s.latest_version, s.updated_at,
				       (SELECT count(*) FROM bot b JOIN strategy_version v ON v.id = b.strategy_version_id
				         WHERE v.strategy_id = s.id AND NOT b.deleted) AS bot_count,
				       (SELECT count(*) FROM bot b JOIN strategy_version v ON v.id = b.strategy_version_id
				         WHERE v.strategy_id = s.id AND NOT b.deleted AND b.status = 'RUNNING') AS running_bots,
				       bj.id AS bt_id, bj.total_return_pct AS bt_return, bj.max_drawdown_pct AS bt_mdd,
				       bj.symbols[1] AS bt_symbol, bj.bar_interval AS bt_interval
				  FROM strategy s
				  LEFT JOIN LATERAL (
				       SELECT j.* FROM backtest_job j JOIN strategy_version v ON v.id = j.strategy_version_id
				        WHERE v.strategy_id = s.id AND j.status = 'COMPLETED' AND j.parent_job_id IS NULL
				        ORDER BY j.id DESC LIMIT 1) bj ON true
				 WHERE NOT s.deleted
				 ORDER BY s.updated_at DESC
				""", (rs, i) -> {
			Map<String, Object> m = new LinkedHashMap<>();
			m.put("id", rs.getLong("id"));
			m.put("name", rs.getString("name"));
			m.put("description", rs.getString("description"));
			m.put("defaultInterval", rs.getString("default_interval"));
			m.put("latestVersion", rs.getInt("latest_version"));
			m.put("updatedAt", rs.getTimestamp("updated_at").toInstant());
			m.put("botCount", rs.getInt("bot_count"));
			m.put("runningBots", rs.getInt("running_bots"));
			if (rs.getObject("bt_id") != null) {
				m.put("lastBacktest", Map.of("id", rs.getLong("bt_id"), "returnPct", rs.getBigDecimal("bt_return"),
						"mddPct", rs.getBigDecimal("bt_mdd"), "symbol", String.valueOf(rs.getString("bt_symbol")),
						"interval", rs.getString("bt_interval")));
			}
			return m;
		});
	}

	public Map<String, Object> get(long id) {
		Map<String, Object> s = jdbc.query("SELECT * FROM strategy WHERE id = ? AND NOT deleted", rs -> rs.next() ? row(rs) : null, id);
		if (s == null) throw new BusinessException(ErrorCode.NOT_FOUND, "전략을 찾을 수 없습니다");
		List<Map<String, Object>> versions = jdbc.query(
				"SELECT * FROM strategy_version WHERE strategy_id = ? ORDER BY version DESC", (rs, i) -> versionRow(rs), id);
		s.put("versions", versions.stream().map(v -> Map.of("id", v.get("id"), "version", v.get("version"),
				"changeNote", java.util.Objects.toString(v.get("changeNote"), ""), "createdAt", v.get("createdAt"))).toList());
		s.put("latest", versions.isEmpty() ? null : versions.get(0));
		return s;
	}

	/** 특정 버전 (엔진 실행용) */
	public Map<String, Object> version(long versionId) {
		Map<String, Object> v = jdbc.query("""
				SELECT v.*, s.name AS strategy_name FROM strategy_version v JOIN strategy s ON s.id = v.strategy_id
				 WHERE v.id = ?""", rs -> {
			if (!rs.next()) return null;
			Map<String, Object> m = versionRow(rs);
			m.put("strategyName", rs.getString("strategy_name"));
			return m;
		}, versionId);
		if (v == null) throw new BusinessException(ErrorCode.NOT_FOUND, "전략 버전을 찾을 수 없습니다");
		return v;
	}

	// ------------------------------------------------------------------ 저장

	@Transactional
	public long create(StrategyInput in) {
		validate(in);
		if (Boolean.TRUE.equals(jdbc.queryForObject("SELECT exists(SELECT 1 FROM strategy WHERE name = ? AND NOT deleted)",
				Boolean.class, in.name().trim()))) {
			throw new BusinessException(ErrorCode.DUPLICATE, "같은 이름의 전략이 있습니다");
		}
		GeneratedKeyHolder key = new GeneratedKeyHolder();
		jdbc.update(c -> {
			var ps = c.prepareStatement("""
					INSERT INTO strategy (name, description, strategy_type, default_interval, latest_version)
					VALUES (?, ?, 'RULE', ?, 1)""", new String[] { "id" });
			ps.setString(1, in.name().trim());
			ps.setString(2, in.description());
			ps.setString(3, in.defaultInterval());
			return ps;
		}, key);
		long id = key.getKey().longValue();
		insertVersion(id, 1, in);
		return id;
	}

	/** 수정 = 새 버전 추가 */
	@Transactional
	public int update(long id, StrategyInput in) {
		validate(in);
		get(id);
		if (Boolean.TRUE.equals(jdbc.queryForObject("SELECT exists(SELECT 1 FROM strategy WHERE name = ? AND id <> ? AND NOT deleted)",
				Boolean.class, in.name().trim(), id))) {
			throw new BusinessException(ErrorCode.DUPLICATE, "같은 이름의 전략이 있습니다");
		}
		int next = jdbc.queryForObject("SELECT latest_version + 1 FROM strategy WHERE id = ?", Integer.class, id);
		jdbc.update("UPDATE strategy SET name = ?, description = ?, default_interval = ?, latest_version = ?, updated_at = now() WHERE id = ?",
				in.name().trim(), in.description(), in.defaultInterval(), next, id);
		insertVersion(id, next, in);
		return next;
	}

	@Transactional
	public void delete(long id) {
		Integer running = jdbc.queryForObject("""
				SELECT count(*) FROM bot b JOIN strategy_version v ON v.id = b.strategy_version_id
				 WHERE v.strategy_id = ? AND NOT b.deleted AND b.status IN ('RUNNING','PAUSED')""", Integer.class, id);
		if (running != null && running > 0) {
			throw new BusinessException(ErrorCode.INVALID_STATE, "이 전략으로 실행 중인 봇이 있어 삭제할 수 없습니다");
		}
		jdbc.update("UPDATE strategy SET deleted = true, updated_at = now() WHERE id = ?", id);
	}

	private void insertVersion(long strategyId, int version, StrategyInput in) {
		jdbc.update("""
				INSERT INTO strategy_version (strategy_id, version, param_schema_json, definition_json, change_note)
				VALUES (?, ?, ?::jsonb, ?::jsonb, ?)""",
				strategyId, version, json.write(in.paramSchema() == null ? List.of() : in.paramSchema()),
				json.write(in.definition()), in.changeNote());
	}

	// ------------------------------------------------------------------ 검증 / 신호 미리보기

	public void validate(StrategyInput in) {
		if (in.name() == null || in.name().isBlank() || in.name().length() > 50) {
			throw new BusinessException(ErrorCode.VALIDATION_FAILED, "전략 이름은 1~50자로 입력하세요");
		}
		if (!INTERVALS.contains(in.defaultInterval())) {
			throw new BusinessException(ErrorCode.VALIDATION_FAILED, "지원하지 않는 인터벌");
		}
		if (in.definition() == null) {
			throw new BusinessException(ErrorCode.VALIDATION_FAILED, "조건이 비어 있습니다");
		}
		try {
			new RuleStrategy(in.definition(), defaultParams(in.paramSchema())).validate();
		}
		catch (IllegalArgumentException e) {
			throw new BusinessException(ErrorCode.VALIDATION_FAILED, e.getMessage());
		}
	}

	/** 최근 봉에서 진입 신호가 난 위치 (차트 표시용) */
	public Map<String, Object> preview(StrategyInput in, String symbol, String interval, Map<String, Double> params) {
		validate(in);
		Map<String, Double> p = new LinkedHashMap<>(defaultParams(in.paramSchema()));
		if (params != null) p.putAll(params);
		var candles = marketService.candles(ExchangeType.BINANCE_FUTURES, symbol, interval, null, null, 500);
		Bars bars = Bars.of(candles);
		RuleStrategy s = new RuleStrategy(in.definition(), p).prepare(bars);
		List<Map<String, Object>> signals = new ArrayList<>();
		int longs = 0, shorts = 0;
		for (int i = 1; i < bars.size; i++) {
			boolean l = s.entry(Dir.LONG, i), sh = s.entry(Dir.SHORT, i);
			if (l) { longs++; signals.add(Map.of("t", bars.time[i], "type", "LONG", "price", bars.close[i])); }
			if (sh) { shorts++; signals.add(Map.of("t", bars.time[i], "type", "SHORT", "price", bars.close[i])); }
		}
		Map<String, Object> out = new LinkedHashMap<>();
		out.put("symbol", symbol.toUpperCase());
		out.put("interval", interval);
		out.put("longSignals", longs);
		out.put("shortSignals", shorts);
		out.put("signals", signals);
		out.put("candles", candles.stream().map(c -> Map.of("t", c.openTime(), "o", c.open(), "h", c.high(), "l", c.low(), "c", c.close())).toList());
		return out;
	}

	/** 파라미터 스키마의 기본값 */
	public static Map<String, Double> defaultParams(List<Map<String, Object>> schema) {
		Map<String, Double> p = new LinkedHashMap<>();
		if (schema != null) {
			for (Map<String, Object> f : schema) {
				Object name = f.get("name");
				Object def = f.get("default");
				if (name == null || String.valueOf(name).isBlank()) {
					throw new BusinessException(ErrorCode.VALIDATION_FAILED, "파라미터 이름이 비어 있습니다");
				}
				if (!String.valueOf(name).matches("[A-Za-z_][A-Za-z0-9_]{0,29}")) {
					throw new BusinessException(ErrorCode.VALIDATION_FAILED, "파라미터 이름은 영문/숫자/_ 만 가능합니다: " + name);
				}
				try {
					p.put(String.valueOf(name), Double.parseDouble(String.valueOf(def)));
				}
				catch (NumberFormatException e) {
					throw new BusinessException(ErrorCode.VALIDATION_FAILED, "파라미터 기본값이 숫자가 아닙니다: " + name);
				}
			}
		}
		return p;
	}

	// ------------------------------------------------------------------ row mapping

	private Map<String, Object> row(ResultSet rs) throws SQLException {
		Map<String, Object> m = new LinkedHashMap<>();
		m.put("id", rs.getLong("id"));
		m.put("name", rs.getString("name"));
		m.put("description", rs.getString("description"));
		m.put("defaultInterval", rs.getString("default_interval"));
		m.put("latestVersion", rs.getInt("latest_version"));
		m.put("createdAt", ts(rs, "created_at"));
		m.put("updatedAt", ts(rs, "updated_at"));
		return m;
	}

	private Map<String, Object> versionRow(ResultSet rs) throws SQLException {
		Map<String, Object> m = new LinkedHashMap<>();
		m.put("id", rs.getLong("id"));
		m.put("strategyId", rs.getLong("strategy_id"));
		m.put("version", rs.getInt("version"));
		m.put("paramSchema", json.list(rs.getString("param_schema_json")));
		m.put("definition", json.map(rs.getString("definition_json")));
		m.put("changeNote", rs.getString("change_note"));
		m.put("createdAt", ts(rs, "created_at"));
		return m;
	}

	private static Instant ts(ResultSet rs, String col) throws SQLException {
		var t = rs.getTimestamp(col);
		return t == null ? null : t.toInstant();
	}
}

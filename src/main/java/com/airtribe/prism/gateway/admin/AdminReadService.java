package com.airtribe.prism.gateway.admin;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import com.airtribe.prism.gateway.money.CostFormatter;

@Service
public class AdminReadService {

	private static final DateTimeFormatter INSTANT = DateTimeFormatter.ISO_INSTANT;

	private final JdbcTemplate jdbc;

	private final Clock clock;

	public AdminReadService(JdbcTemplate jdbc, Clock clock) {
		this.jdbc = jdbc;
		this.clock = clock;
	}

	public Map<String, Object> usage(String key, String fromRaw, String toRaw) {
		String virtualKey = requiredKey(key);
		LocalDate from = parseDate(fromRaw, "from");
		LocalDate to = parseDate(toRaw, "to");
		if (from.isAfter(to)) {
			throw AdminFailure.invalid("Query parameter 'from' must be on or before 'to'.");
		}
		YearMonth start = YearMonth.from(from);
		YearMonth end = YearMonth.from(to);
		Map<String, Object> totals = jdbc.queryForMap("""
				SELECT COALESCE(SUM(requests), 0) AS requests,
				       COALESCE(SUM(prompt_tokens), 0) AS prompt_tokens,
				       COALESCE(SUM(completion_tokens), 0) AS completion_tokens,
				       COALESCE(SUM(cost_usd), 0) AS cost_usd,
				       COALESCE(SUM(cache_hits), 0) AS cache_hits,
				       COALESCE(SUM(reserved_usd), 0) AS reserved_usd
				FROM usage_periods
				WHERE virtual_key = ? AND period >= ? AND period <= ?
				""", virtualKey, start.toString(), end.toString());
		Instant rangeStart = start.atDay(1).atStartOfDay(ZoneOffset.UTC).toInstant();
		Instant rangeEnd = end.plusMonths(1).atDay(1).atStartOfDay(ZoneOffset.UTC).toInstant();
		Map<String, Object> logged = jdbc.queryForMap("""
				SELECT COALESCE(SUM(prompt_tokens), 0) AS prompt_tokens,
				       COALESCE(SUM(completion_tokens), 0) AS completion_tokens
				FROM request_logs
				WHERE virtual_key = ?
				  AND outcome IN ('ok', 'completed', 'cache_hit')
				  AND created_at >= ? AND created_at < ?
				""", virtualKey, Timestamp.from(rangeStart), Timestamp.from(rangeEnd));
		Map<String, Object> body = new LinkedHashMap<>();
		body.put("key", virtualKey);
		body.put("from", from.toString());
		body.put("to", to.toString());
		body.put("requests", asLong(totals.get("requests")));
		body.put("prompt_tokens", asLong(totals.get("prompt_tokens")));
		body.put("completion_tokens", asLong(totals.get("completion_tokens")));
		body.put("cost_usd", CostFormatter.format(asMoney(totals.get("cost_usd"))));
		body.put("cache_hits", asLong(totals.get("cache_hits")));
		body.put("reserved_usd", CostFormatter.format(asMoney(totals.get("reserved_usd"))));
		body.put("reserved_usd_note", "in-flight budget, not spend");
		body.put("logged_prompt_tokens", asLong(logged.get("prompt_tokens")));
		body.put("logged_completion_tokens", asLong(logged.get("completion_tokens")));
		body.put("period_grain", "whole UTC calendar months overlapping from and to");
		return body;
	}

	public Map<String, Object> logs(String key, String limitRaw) {
		String virtualKey = optionalKey(key);
		int limit = pageSize(limitRaw);
		List<Map<String, Object>> rows = jdbc.query("""
				SELECT id, created_at, virtual_key, requested_model, resolved_model, provider, status_code, outcome,
				       prompt_tokens, completion_tokens, cost_usd, cache_result, fallback, retries, latency_ms,
				       routed_tier, routed_reason, error_code
				FROM request_logs
				WHERE (CAST(? AS text) IS NULL OR virtual_key = ?)
				ORDER BY id DESC
				LIMIT ?
				""", (rs, row) -> logRow(rs), virtualKey, virtualKey, limit);
		Map<String, Object> body = new LinkedHashMap<>();
		body.put("logs", rows);
		return body;
	}

	public Map<String, Object> cacheStats(String key) {
		String virtualKey = optionalKey(key);
		Map<String, Object> counts = jdbc.queryForMap("""
				SELECT COUNT(*) FILTER (
				         WHERE outcome = 'cache_hit'
				            OR (outcome IN ('ok', 'completed') AND cache_result = 'hit')
				       ) AS hits,
				       COUNT(*) FILTER (
				         WHERE outcome IN ('ok', 'completed') AND cache_result = 'miss'
				       ) AS misses
				FROM request_logs
				WHERE (CAST(? AS text) IS NULL OR virtual_key = ?)
				""", virtualKey, virtualKey);
		long hits = asLong(counts.get("hits"));
		long misses = asLong(counts.get("misses"));
		String month = YearMonth.now(clock).toString();
		Map<String, Object> monthTotals = jdbc.queryForMap("""
				SELECT COALESCE(SUM(requests), 0) AS requests,
				       COALESCE(SUM(cache_hits), 0) AS cache_hits
				FROM usage_periods
				WHERE period = ? AND (CAST(? AS text) IS NULL OR virtual_key = ?)
				""", month, virtualKey, virtualKey);
		Map<String, Object> body = new LinkedHashMap<>();
		body.put("key", virtualKey);
		body.put("hits", hits);
		body.put("misses", misses);
		body.put("hit_rate", hitRate(hits, misses));
		body.put("month", month);
		body.put("month_requests", asLong(monthTotals.get("requests")));
		body.put("month_cache_hits", asLong(monthTotals.get("cache_hits")));
		return body;
	}

	static int pageSize(String raw) {
		if (raw == null || raw.isBlank()) {
			return 50;
		}
		int parsed;
		try {
			parsed = Integer.parseInt(raw.trim());
		}
		catch (NumberFormatException ex) {
			throw AdminFailure.invalid("Query parameter 'limit' must be an integer.");
		}
		if (parsed < 1) {
			throw AdminFailure.invalid("Query parameter 'limit' must be at least 1.");
		}
		return Math.min(parsed, 200);
	}

	private String requiredKey(String key) {
		if (key == null || key.isBlank()) {
			throw AdminFailure.invalid("Query parameter 'key' is required.");
		}
		String trimmed = key.trim();
		requireKnown(trimmed);
		return trimmed;
	}

	private String optionalKey(String key) {
		if (key == null || key.isBlank()) {
			return null;
		}
		String trimmed = key.trim();
		requireKnown(trimmed);
		return trimmed;
	}

	private void requireKnown(String virtualKey) {
		Integer found = jdbc.queryForObject("SELECT COUNT(*) FROM virtual_keys WHERE virtual_key = ?", Integer.class,
				virtualKey);
		if (found == null || found == 0) {
			throw AdminFailure.notFound();
		}
	}

	private static LocalDate parseDate(String raw, String name) {
		if (raw == null || raw.isBlank()) {
			throw AdminFailure.invalid("Query parameters 'from' and 'to' are required (yyyy-MM-dd).");
		}
		try {
			return LocalDate.parse(raw.trim());
		}
		catch (DateTimeParseException ex) {
			throw AdminFailure.invalid("Query parameter '" + name + "' must be yyyy-MM-dd.");
		}
	}

	private static Map<String, Object> logRow(ResultSet rs) throws SQLException {
		Map<String, Object> row = new LinkedHashMap<>();
		row.put("request_id", asLong(rs.getObject("id")));
		row.put("virtual_key", rs.getString("virtual_key"));
		row.put("requested_model", rs.getString("requested_model"));
		row.put("resolved_provider", rs.getString("provider"));
		row.put("resolved_model", rs.getString("resolved_model"));
		row.put("status", rs.getString("outcome"));
		row.put("http_status", rs.getObject("status_code") == null ? null : asLong(rs.getObject("status_code")));
		row.put("prompt_tokens", nullableLong(rs.getObject("prompt_tokens")));
		row.put("completion_tokens", nullableLong(rs.getObject("completion_tokens")));
		row.put("cost_usd", CostFormatter.format(rs.getBigDecimal("cost_usd")));
		row.put("cache", rs.getString("cache_result"));
		row.put("fallback", rs.getObject("fallback") == null ? null : rs.getBoolean("fallback"));
		row.put("retries", rs.getObject("retries") == null ? null : asLong(rs.getObject("retries")));
		row.put("latency_ms", rs.getObject("latency_ms") == null ? null : asLong(rs.getObject("latency_ms")));
		row.put("route_reason", routeReason(rs.getString("routed_tier"), rs.getString("routed_reason")));
		row.put("error_code", rs.getString("error_code"));
		row.put("created_at", formatTime(rs.getTimestamp("created_at")));
		return row;
	}

	static String routeReason(String tier, String reason) {
		String tierText = blankToNull(tier);
		String reasonText = blankToNull(reason);
		if (tierText == null) {
			return reasonText;
		}
		if (reasonText == null) {
			return tierText;
		}
		return tierText + ": " + reasonText;
	}

	private static String blankToNull(String value) {
		if (value == null || value.isBlank()) {
			return null;
		}
		return value;
	}

	private static String formatTime(Timestamp timestamp) {
		if (timestamp == null) {
			return null;
		}
		return INSTANT.format(timestamp.toInstant());
	}

	private static double hitRate(long hits, long misses) {
		long total = hits + misses;
		if (total == 0) {
			return 0.0;
		}
		return BigDecimal.valueOf(hits).divide(BigDecimal.valueOf(total), 6, RoundingMode.HALF_UP).doubleValue();
	}

	private static long asLong(Object value) {
		if (value == null) {
			return 0L;
		}
		if (value instanceof Number number) {
			return number.longValue();
		}
		return Long.parseLong(value.toString());
	}

	private static Long nullableLong(Object value) {
		if (value == null) {
			return null;
		}
		return asLong(value);
	}

	private static BigDecimal asMoney(Object value) {
		if (value == null) {
			return BigDecimal.ZERO;
		}
		if (value instanceof BigDecimal decimal) {
			return decimal;
		}
		return new BigDecimal(value.toString());
	}

}

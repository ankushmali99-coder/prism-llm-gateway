package com.airtribe.prism.gateway.limits;

import java.math.BigDecimal;
import java.sql.Array;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.YearMonth;
import java.util.List;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import com.airtribe.prism.gateway.error.Authentication;
import com.airtribe.prism.gateway.error.BudgetExceeded;
import com.airtribe.prism.gateway.error.ModelNotAllowed;
import com.airtribe.prism.gateway.error.RateLimit;

@Service
public class LimitsService {

	// tokens_per_minute is stored on the key and is not enforced. The token count
	// is only known after the provider responds, so an atomic token window is a known limitation.

	private final JdbcTemplate jdbc;

	private final TransactionTemplate transactions;

	private final Clock clock;

	public LimitsService(JdbcTemplate jdbc, TransactionTemplate transactions, Clock clock) {
		this.jdbc = jdbc;
		this.transactions = transactions;
		this.clock = clock;
	}

	public Tenant authenticate(String authorization) {
		String token = bearerToken(authorization);
		if (token == null) {
			throw new Authentication();
		}
		List<Tenant> rows = jdbc.query("""
				SELECT virtual_key, monthly_budget_usd, requests_per_minute, model_allowlist, status,
				       cache_enabled, cache_similarity_threshold
				FROM virtual_keys
				WHERE virtual_key = ?
				""", (rs, row) -> {
			Array allowlist = rs.getArray("model_allowlist");
			String[] models = allowlist == null ? new String[0] : (String[]) allowlist.getArray();
			Double threshold = rs.getObject("cache_similarity_threshold") == null ? null
					: rs.getDouble("cache_similarity_threshold");
			return new Tenant(rs.getString("virtual_key"), rs.getBigDecimal("monthly_budget_usd"),
					rs.getInt("requests_per_minute"), List.of(models), rs.getString("status"), rs.getBoolean("cache_enabled"),
					threshold);
		}, token);
		if (rows.isEmpty() || rows.get(0).status() == null || !"active".equalsIgnoreCase(rows.get(0).status())) {
			throw new Authentication();
		}
		return rows.get(0);
	}

	public void checkAllowlist(Tenant tenant, String requestedModel) {
		if (!tenant.allowlist().contains(requestedModel)) {
			throw new ModelNotAllowed(requestedModel, tenant.allowlist());
		}
	}

	// The increment and the limit check are one statement. INSERT ... ON CONFLICT
	// locks the window row, then adds 1 only while count is still under the limit.
	// A concurrent request cannot read the old count and also commit, so the window
	// cannot admit more requests than the limit. A limit of 0 is rejected before
	// this statement, because a fresh INSERT would otherwise admit the first call.
	public void consumeRateLimit(Tenant tenant) {
		if (tenant.requestsPerMinute() <= 0) {
			throw new RateLimit(0, 60);
		}
		pruneRateLimitWindows();
		Instant windowStart = Instant.ofEpochSecond(clock.instant().getEpochSecond() / 60 * 60);
		List<Integer> admitted = jdbc.query("""
				INSERT INTO rate_limit_windows (virtual_key, window_start, count)
				VALUES (?, ?, 1)
				ON CONFLICT (virtual_key, window_start) DO UPDATE
				SET count = rate_limit_windows.count + 1
				WHERE rate_limit_windows.count < ?
				RETURNING count
				""", (rs, row) -> rs.getInt(1), tenant.virtualKey(), Timestamp.from(windowStart), tenant.requestsPerMinute());
		if (admitted.isEmpty()) {
			long secondsLeft = Duration.between(clock.instant(), windowStart.plusSeconds(60)).toSeconds();
			throw new RateLimit(tenant.requestsPerMinute(), (int) Math.max(1, secondsLeft));
		}
	}

	public BigDecimal reserveBudget(Tenant tenant, BigDecimal estimate) {
		String period = YearMonth.now(clock).toString();
		BigDecimal reservation = estimate == null ? BigDecimal.ZERO : estimate;
		Boolean reserved = transactions.execute(status -> {
			jdbc.update("""
					INSERT INTO usage_periods (virtual_key, period)
					VALUES (?, ?)
					ON CONFLICT DO NOTHING
					""", tenant.virtualKey(), period);
			int updated = jdbc.update("""
					UPDATE usage_periods
					SET reserved_usd = reserved_usd + ?
					WHERE virtual_key = ? AND period = ?
					  AND cost_usd + reserved_usd + ? <= ?
					""", reservation, tenant.virtualKey(), period, reservation, tenant.monthlyBudgetUsd());
			return updated == 1;
		});
		if (reserved == null || !reserved) {
			throw new BudgetExceeded(tenant.monthlyBudgetUsd());
		}
		return reservation;
	}

	public void settle(Tenant tenant, BigDecimal reservation, BigDecimal actualCost, long promptTokens, long completionTokens,
			boolean cacheHit) {
		String period = YearMonth.now(clock).toString();
		transactions.executeWithoutResult(status -> {
			jdbc.update("""
					INSERT INTO usage_periods (virtual_key, period)
					VALUES (?, ?)
					ON CONFLICT DO NOTHING
					""", tenant.virtualKey(), period);
			jdbc.update("""
					UPDATE usage_periods
					SET reserved_usd = GREATEST(0, reserved_usd - ?),
					    cost_usd = cost_usd + ?,
					    requests = requests + 1,
					    prompt_tokens = prompt_tokens + ?,
					    completion_tokens = completion_tokens + ?,
					    cache_hits = cache_hits + ?
					WHERE virtual_key = ? AND period = ?
					""", reservation, actualCost, promptTokens, completionTokens, cacheHit ? 1 : 0, tenant.virtualKey(), period);
		});
	}

	/**
	 * Deletes windows that have already closed. The current minute is not a candidate,
	 * so a prune cannot lower the count that {@link #consumeRateLimit} is admitting against.
	 */
	public int pruneRateLimitWindows() {
		Instant windowStart = Instant.ofEpochSecond(clock.instant().getEpochSecond() / 60 * 60);
		return jdbc.update("DELETE FROM rate_limit_windows WHERE window_start < ?", Timestamp.from(windowStart));
	}

	public void release(Tenant tenant, BigDecimal reservation) {
		String period = YearMonth.now(clock).toString();
		jdbc.update("""
				UPDATE usage_periods
				SET reserved_usd = GREATEST(0, reserved_usd - ?)
				WHERE virtual_key = ? AND period = ?
				""", reservation, tenant.virtualKey(), period);
	}

	public static String bearerToken(String authorization) {
		if (authorization == null) {
			return null;
		}
		String trimmed = authorization.trim();
		if (trimmed.length() < 7 || !trimmed.regionMatches(true, 0, "Bearer", 0, 6) || !Character.isWhitespace(trimmed.charAt(6))) {
			return null;
		}
		String token = trimmed.substring(7).trim();
		return token.isEmpty() ? null : token;
	}

	public record Tenant(String virtualKey, BigDecimal monthlyBudgetUsd, int requestsPerMinute, List<String> allowlist,
			String status, boolean cacheEnabled, Double cacheSimilarityThreshold) {
	}

}

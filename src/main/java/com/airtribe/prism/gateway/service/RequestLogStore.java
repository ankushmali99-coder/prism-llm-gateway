package com.airtribe.prism.gateway.service;

import java.sql.PreparedStatement;
import java.sql.Types;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

@Component
public class RequestLogStore {

	private static final Logger log = LoggerFactory.getLogger(RequestLogStore.class);

	private final JdbcTemplate jdbc;

	public RequestLogStore(JdbcTemplate jdbc) {
		this.jdbc = jdbc;
	}

	public void insert(CompletionTrace trace) {
		try {
			jdbc.update(connection -> {
				PreparedStatement statement = connection.prepareStatement("""
						INSERT INTO request_logs (
						    virtual_key, requested_model, resolved_model, provider, status_code, outcome,
						    prompt_tokens, completion_tokens, cost_usd, cache_result, fallback, retries,
						    attempt_trail, routed_tier, routed_reason, latency_ms, error_code
						) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, CAST(? AS jsonb), ?, ?, ?, ?)
						""");
				statement.setString(1, trace.virtualKey);
				statement.setString(2, trace.requestedModel);
				statement.setString(3, trace.resolvedModel);
				statement.setString(4, trace.provider);
				if (trace.statusCode == null) {
					statement.setNull(5, Types.INTEGER);
				}
				else {
					statement.setInt(5, trace.statusCode);
				}
				statement.setString(6, trace.outcome);
				if (trace.promptTokens == null) {
					statement.setNull(7, Types.BIGINT);
				}
				else {
					statement.setLong(7, trace.promptTokens);
				}
				if (trace.completionTokens == null) {
					statement.setNull(8, Types.BIGINT);
				}
				else {
					statement.setLong(8, trace.completionTokens);
				}
				if (trace.cost == null) {
					statement.setNull(9, Types.NUMERIC);
				}
				else {
					statement.setBigDecimal(9, trace.cost);
				}
				statement.setString(10, trace.cacheResult);
				statement.setBoolean(11, trace.fallback);
				statement.setInt(12, trace.retries);
				if (trace.attemptTrail == null) {
					statement.setNull(13, Types.VARCHAR);
				}
				else {
					statement.setString(13, trace.attemptTrail);
				}
				statement.setString(14, trace.routedTier);
				statement.setString(15, trace.routedReason);
				if (trace.latencyMs == null) {
					statement.setNull(16, Types.INTEGER);
				}
				else {
					statement.setInt(16, trace.latencyMs);
				}
				statement.setString(17, trace.errorCode);
				return statement;
			});
		}
		catch (RuntimeException ex) {
			log.warn("Could not write the request log ({})", ex.getClass().getSimpleName());
		}
	}

	public static String truncateKey(String token) {
		if (token == null || token.isBlank()) {
			return null;
		}
		String trimmed = token.trim();
		return trimmed.length() <= 128 ? trimmed : trimmed.substring(0, 128);
	}

}

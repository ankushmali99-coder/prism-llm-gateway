package com.airtribe.prism.gateway.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.closeTo;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import com.airtribe.prism.gateway.config.PrismSettings;
import com.airtribe.prism.gateway.limits.LimitsService;
import com.airtribe.prism.gateway.money.TokenCost;

@SpringBootTest
@AutoConfigureMockMvc
class AdminReadTest {

	private static final String ADMIN = "prism-admin-dev";

	private static final String SEARCH = "prism-sk-search-1a2b3c";

	private static final String FREE = "prism-sk-free-7g8h9i";

	@Autowired
	private MockMvc mockMvc;

	@Autowired
	private JdbcTemplate jdbc;

	@Autowired
	private PrismSettings settings;

	@Autowired
	private LimitsService limits;

	@DynamicPropertySource
	static void avoidOnnx(DynamicPropertyRegistry registry) {
		registry.add("prism.embedder-dir", () -> "build/admin-no-onnx");
	}

	@BeforeEach
	void clean() {
		jdbc.update("DELETE FROM request_logs");
		jdbc.update("DELETE FROM rate_limit_windows");
		jdbc.update("DELETE FROM usage_periods");
		jdbc.update("DELETE FROM cache_entries");
	}

	@Test
	void adminTokenIsRequired() throws Exception {
		mockMvc.perform(get("/admin/usage").param("key", SEARCH).param("from", "2026-12-01").param("to", "2026-12-31"))
				.andExpect(status().isUnauthorized())
				.andExpect(jsonPath("$.error.type").value("authentication_error"))
				.andExpect(jsonPath("$.error.code").value("authentication_error"))
				.andExpect(jsonPath("$.error.message").value("Invalid API key."));
		mockMvc.perform(get("/admin/logs").header("Authorization", "Bearer wrong-admin")).andExpect(status().isUnauthorized());
		assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM request_logs", Integer.class)).isZero();
	}

	@Test
	void virtualKeyIsRejectedOnUsage() throws Exception {
		mockMvc.perform(get("/admin/usage").header("Authorization", "Bearer " + FREE).param("key", FREE)
				.param("from", "2026-12-01").param("to", "2026-12-31"))
				.andExpect(status().isUnauthorized())
				.andExpect(jsonPath("$.error.type").value("authentication_error"));
	}

	@Test
	void blankAdminKeyRefusesTheCall() throws Exception {
		String previous = settings.getAdminKey();
		settings.setAdminKey(" ");
		try {
			mockMvc.perform(get("/admin/cache/stats").header("Authorization", "Bearer " + previous))
					.andExpect(status().isUnauthorized());
		}
		finally {
			settings.setAdminKey(previous);
		}
	}

	@Test
	void unknownKeyIsNotFound() throws Exception {
		mockMvc.perform(get("/admin/usage").header("Authorization", "Bearer " + ADMIN).param("key", "prism-sk-missing")
				.param("from", "2026-12-01").param("to", "2026-12-31"))
				.andExpect(status().isNotFound())
				.andExpect(jsonPath("$.error.type").value("not_found_error"));
		mockMvc.perform(get("/admin/logs").header("Authorization", "Bearer " + ADMIN).param("key", "prism-sk-missing"))
				.andExpect(status().isNotFound());
		mockMvc.perform(get("/admin/cache/stats").header("Authorization", "Bearer " + ADMIN).param("key", "prism-sk-missing"))
				.andExpect(status().isNotFound());
	}

	@Test
	void usageSumsWholeMonthsAndFormatsCostToEightDecimals() throws Exception {
		insertUsage(SEARCH, "2026-06", 2, 10, 20, "0.00000195", "0.10000000", 0);
		insertUsage(SEARCH, "2026-07", 3, 4, 5, "0.00000010", "0.00000000", 1);
		insertUsage(SEARCH, "2026-08", 9, 100, 100, "1.00000000", "0.00000000", 0);
		insertLog(SEARCH, Instant.parse("2026-06-20T00:00:00Z"), "ok", 200, 5L, 2L, "0.00000195", "miss", "fast", null);
		insertLog(SEARCH, Instant.parse("2026-07-02T00:00:00Z"), "cache_hit", 200, 7L, 3L, "0.00000000", "hit", null, null);
		insertLog(SEARCH, Instant.parse("2026-07-03T00:00:00Z"), "rejected_rate_limit", 429, 99L, 99L, "0.00000000", "miss",
				null, "rate_limit_exceeded");
		insertLog(SEARCH, Instant.parse("2026-08-01T00:00:00Z"), "ok", 200, 50L, 50L, "1.00000000", "miss", null, null);

		String body = mockMvc
				.perform(get("/admin/usage").header("Authorization", "Bearer " + ADMIN).param("key", SEARCH)
						.param("from", "2026-06-15").param("to", "2026-07-02"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.requests").value(5))
				.andExpect(jsonPath("$.prompt_tokens").value(14))
				.andExpect(jsonPath("$.completion_tokens").value(25))
				.andExpect(jsonPath("$.cache_hits").value(1))
				.andExpect(jsonPath("$.cost_usd").value("0.00000205"))
				.andExpect(jsonPath("$.reserved_usd").value("0.10000000"))
				.andExpect(jsonPath("$.reserved_usd_note").value("in-flight budget, not spend"))
				.andExpect(jsonPath("$.logged_prompt_tokens").value(12))
				.andExpect(jsonPath("$.logged_completion_tokens").value(5))
				.andExpect(jsonPath("$.period_grain").value("whole UTC calendar months overlapping from and to"))
				.andReturn()
				.getResponse()
				.getContentAsString();
		assertThat(body).contains("\"cost_usd\":\"0.00000205\"");
	}

	@Test
	void knownKeyWithNoUsageReturnsZeros() throws Exception {
		mockMvc.perform(get("/admin/usage").header("Authorization", "Bearer " + ADMIN).param("key", FREE)
				.param("from", "2020-01-01").param("to", "2020-01-31"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.requests").value(0))
				.andExpect(jsonPath("$.cost_usd").value("0.00000000"))
				.andExpect(jsonPath("$.logged_prompt_tokens").value(0));
	}

	@Test
	void cacheHitAddsARequestAndNotUsageTokens() throws Exception {
		LimitsService.Tenant tenant = new LimitsService.Tenant(SEARCH, new BigDecimal("50.00000000"), 60, List.of("fast"),
				"active", true, 0.92);
		limits.settle(tenant, TokenCost.zero(), new BigDecimal("0.00000195"), 5, 2, false);
		limits.settle(tenant, TokenCost.zero(), TokenCost.zero(), 0, 0, true);
		insertLog(SEARCH, Instant.now(), "ok", 200, 5L, 2L, "0.00000195", "miss", null, null);
		insertLog(SEARCH, Instant.now(), "cache_hit", 200, 5L, 2L, "0.00000000", "hit", null, null);
		LocalDate today = LocalDate.now(ZoneOffset.UTC);
		mockMvc.perform(get("/admin/usage").header("Authorization", "Bearer " + ADMIN).param("key", SEARCH)
				.param("from", today.toString()).param("to", today.toString()))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.requests").value(2))
				.andExpect(jsonPath("$.cache_hits").value(1))
				.andExpect(jsonPath("$.prompt_tokens").value(5))
				.andExpect(jsonPath("$.completion_tokens").value(2))
				.andExpect(jsonPath("$.cost_usd").value("0.00000195"))
				.andExpect(jsonPath("$.logged_prompt_tokens").value(10))
				.andExpect(jsonPath("$.logged_completion_tokens").value(4));
	}

	@Test
	void logsAreNewestFirstAndRespectLimit() throws Exception {
		insertLog(SEARCH, Instant.parse("2026-12-01T00:00:00Z"), "ok", 200, 1L, 1L, "0.00000015", "miss", "fast", null);
		insertLog(FREE, Instant.parse("2026-12-01T00:01:00Z"), "completed", 200, null, null, "0.00000000", "miss", "smart",
				"reasoning:prove");
		insertLog(SEARCH, Instant.parse("2026-12-01T00:02:00Z"), "rejected_auth", 401, null, null, null, "miss", null,
				"authentication_error");

		mockMvc.perform(get("/admin/logs").header("Authorization", "Bearer " + ADMIN).param("key", SEARCH).param("limit", "1"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.logs.length()").value(1))
				.andExpect(jsonPath("$.logs[0].status").value("rejected_auth"))
				.andExpect(jsonPath("$.logs[0].http_status").value(401))
				.andExpect(jsonPath("$.logs[0].prompt_tokens").value(nullValue()))
				.andExpect(jsonPath("$.logs[0].cost_usd").value("0.00000000"))
				.andExpect(jsonPath("$.logs[0].error_code").value("authentication_error"));

		mockMvc.perform(get("/admin/logs").header("Authorization", "Bearer " + ADMIN).param("limit", "2"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.logs.length()").value(2))
				.andExpect(jsonPath("$.logs[0].virtual_key").value(SEARCH))
				.andExpect(jsonPath("$.logs[1].virtual_key").value(FREE));

		mockMvc.perform(get("/admin/logs").header("Authorization", "Bearer " + ADMIN).param("key", FREE))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.logs.length()").value(1))
				.andExpect(jsonPath("$.logs[0].resolved_provider").value("beta"))
				.andExpect(jsonPath("$.logs[0].route_reason").value("smart: reasoning:prove"))
				.andExpect(jsonPath("$.logs[0].requested_model").value("fast"));

		assertThat(AdminReadService.pageSize(null)).isEqualTo(50);
		assertThat(AdminReadService.pageSize("9999")).isEqualTo(200);
		assertThat(AdminReadService.routeReason("smart", "reasoning:prove")).isEqualTo("smart: reasoning:prove");
	}

	@Test
	void cacheHitRateIgnoresRejections() throws Exception {
		insertLog(SEARCH, Instant.parse("2026-12-01T00:00:00Z"), "cache_hit", 200, 5L, 2L, "0", "hit", null, null);
		insertLog(SEARCH, Instant.parse("2026-12-01T00:01:00Z"), "ok", 200, 5L, 2L, "0.00000195", "miss", null, null);
		insertLog(SEARCH, Instant.parse("2026-12-01T00:02:00Z"), "rejected_rate_limit", 429, null, null, "0", "miss", null,
				"rate_limit_exceeded");
		insertLog(SEARCH, Instant.parse("2026-12-01T00:03:00Z"), "rejected_budget", 402, null, null, "0", "miss", null,
				"budget_exceeded");
		insertLog(FREE, Instant.parse("2026-12-01T00:04:00Z"), "completed", 200, 1L, 1L, "0", "miss", null, null);
		insertUsage(SEARCH, YearMonth.now(ZoneOffset.UTC).toString(), 4, 5, 2, "0.00000195", "0", 2);

		mockMvc.perform(get("/admin/cache/stats").header("Authorization", "Bearer " + ADMIN).param("key", SEARCH))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.key").value(SEARCH))
				.andExpect(jsonPath("$.hits").value(1))
				.andExpect(jsonPath("$.misses").value(1))
				.andExpect(jsonPath("$.hit_rate").value(0.5))
				.andExpect(jsonPath("$.month_requests").value(4))
				.andExpect(jsonPath("$.month_cache_hits").value(2));

		mockMvc.perform(get("/admin/cache/stats").header("Authorization", "Bearer " + ADMIN))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.hits").value(1))
				.andExpect(jsonPath("$.misses").value(2))
				.andExpect(jsonPath("$.hit_rate", closeTo(0.333333, 0.000001)));
	}

	private void insertUsage(String key, String period, long requests, long prompt, long completion, String cost,
			String reserved, long cacheHits) {
		jdbc.update("""
				INSERT INTO usage_periods (
				    virtual_key, period, requests, prompt_tokens, completion_tokens, cost_usd, reserved_usd, cache_hits
				) VALUES (?, ?, ?, ?, ?, ?, ?, ?)
				""", key, period, requests, prompt, completion, new BigDecimal(cost), new BigDecimal(reserved), cacheHits);
	}

	private void insertLog(String key, Instant createdAt, String outcome, int status, Long prompt, Long completion,
			String cost, String cache, String tier, String reason) {
		String provider = "rejected_auth".equals(outcome) || "rejected_rate_limit".equals(outcome)
				|| "rejected_budget".equals(outcome) ? null : "cache_hit".equals(outcome) ? "cache" : "beta";
		String model = provider == null ? null : "beta-small";
		boolean rejection = outcome != null && outcome.startsWith("rejected");
		jdbc.update(connection -> {
			var statement = connection.prepareStatement("""
					INSERT INTO request_logs (
					    created_at, virtual_key, requested_model, resolved_model, provider, status_code, outcome,
					    prompt_tokens, completion_tokens, cost_usd, cache_result, fallback, retries, routed_tier,
					    routed_reason, latency_ms, error_code
					) VALUES (?, ?, 'fast', ?, ?, ?, ?, ?, ?, ?, ?, false, 0, ?, ?, 12, ?)
					""");
			statement.setTimestamp(1, Timestamp.from(createdAt));
			statement.setString(2, key);
			statement.setString(3, model);
			statement.setString(4, provider);
			statement.setInt(5, status);
			statement.setString(6, outcome);
			if (prompt == null) {
				statement.setNull(7, java.sql.Types.BIGINT);
			}
			else {
				statement.setLong(7, prompt);
			}
			if (completion == null) {
				statement.setNull(8, java.sql.Types.BIGINT);
			}
			else {
				statement.setLong(8, completion);
			}
			if (cost == null) {
				statement.setNull(9, java.sql.Types.NUMERIC);
			}
			else {
				statement.setBigDecimal(9, new BigDecimal(cost));
			}
			statement.setString(10, cache);
			statement.setString(11, rejection ? null : tier);
			statement.setString(12, rejection ? null : reason);
			statement.setString(13, rejection ? reason : null);
			return statement;
		});
	}

}

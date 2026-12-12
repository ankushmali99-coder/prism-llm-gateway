package com.airtribe.prism.gateway.phase4;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.sql.PreparedStatement;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.Optional;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import com.airtribe.prism.gateway.cache.CacheHit;
import com.airtribe.prism.gateway.cache.CacheScope;
import com.airtribe.prism.gateway.cache.Embedder;
import com.airtribe.prism.gateway.cache.SemanticCache;
import com.airtribe.prism.gateway.config.PrismSettings;
import com.airtribe.prism.gateway.dispatch.Dispatcher;
import com.airtribe.prism.gateway.error.Upstream;
import com.airtribe.prism.gateway.money.CostFormatter;
import com.airtribe.prism.gateway.money.PriceTable;
import com.airtribe.prism.gateway.money.TokenCost;
import com.airtribe.prism.gateway.phase4.ScriptedProvider.Mode;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

@SpringBootTest
@AutoConfigureMockMvc
@Import(Phase4GatewayTest.Fakes.class)
class Phase4GatewayTest {

	private static final String SEARCH = "prism-sk-search-1a2b3c";

	private static final String RESEARCH = "prism-sk-research-4d5e6f";

	private static final String FREE = "prism-sk-free-7g8h9i";

	private static final String BUDGET = "prism-sk-budget-demo-0j1k2l";

	private static final String ONE = "prism-sk-phase4-one";

	private static final String LEDGER = "prism-sk-phase4-ledger";

	private static final JsonMapper MAPPER = JsonMapper.builder().build();

	@Autowired
	private MockMvc mockMvc;

	@Autowired
	private JdbcTemplate jdbc;

	@Autowired
	private Dispatcher dispatcher;

	@Autowired
	private PriceTable prices;

	@Autowired
	private SemanticCache semanticCache;

	@Autowired
	private Embedder embedder;

	@Autowired
	@Qualifier("alpha")
	private ScriptedProvider alpha;

	@Autowired
	@Qualifier("beta")
	private ScriptedProvider beta;

	@DynamicPropertySource
	static void noJitter(DynamicPropertyRegistry registry) {
		registry.add("prism.retry-jitter", () -> "false");
	}

	@BeforeEach
	void reset() {
		alpha.reset();
		beta.reset();
		dispatcher.resetState();
		jdbc.update("DELETE FROM request_logs");
		jdbc.update("DELETE FROM rate_limit_windows");
		jdbc.update("DELETE FROM usage_periods");
		jdbc.update("DELETE FROM cache_entries");
	}

	@Test
	void unknownModelCostsNothingAndKnownRatesMatchThePriceTable() {
		assertThat(prices.costUsd("no-such-model", 100, 100)).isEqualByComparingTo("0.00000000");
		assertThat(prices.costUsd("alpha-small", 5, 2)).isEqualByComparingTo("0.00000195");
		assertThat(CostFormatter.format(prices.costUsd("alpha-small", 5, 2))).doesNotContain("E").doesNotContain("e");
	}

	@Test
	void retryThenSuccessDoesNotCallTheFallback() {
		alpha.failTimesThenSucceed(1);
		Dispatcher.DispatchResult result = dispatcher.complete(chain(), MAPPER.createObjectNode());
		assertThat(result.provider()).isEqualTo("alpha");
		assertThat(result.fallback()).isFalse();
		assertThat(alpha.calls()).isEqualTo(2);
		assertThat(beta.calls()).isZero();
	}

	@Test
	void retriesStopAtMaxAttempts() {
		alpha.mode(Mode.UNAVAILABLE);
		beta.mode(Mode.UNAVAILABLE);
		assertThatThrownBy(() -> dispatcher.complete(chain(), MAPPER.createObjectNode())).isInstanceOf(Upstream.class);
		assertThat(alpha.calls()).isEqualTo(3);
		assertThat(beta.calls()).isEqualTo(3);
	}

	@Test
	void badRequestIsNotRetriedAndTheChainContinues() {
		alpha.mode(Mode.BAD_REQUEST);
		Dispatcher.DispatchResult result = dispatcher.complete(chain(), MAPPER.createObjectNode());
		assertThat(alpha.calls()).isEqualTo(1);
		assertThat(beta.calls()).isEqualTo(1);
		assertThat(result.fallback()).isTrue();
		assertThat(result.provider()).isEqualTo("beta");
	}

	@Test
	void allProvidersFailAs502WithoutCredentials() throws Exception {
		alpha.mode(Mode.UNAVAILABLE);
		beta.mode(Mode.UNAVAILABLE);
		assertThatThrownBy(() -> dispatcher.complete(chain(), MAPPER.createObjectNode())).isInstanceOf(Upstream.class)
				.hasMessage("All providers failed")
				.hasMessageNotContaining("mock-key")
				.hasMessageNotContaining("api_key");
		MvcResult result = mockMvc.perform(post("/v1/chat/completions").header("Authorization", "Bearer " + SEARCH)
				.contentType(MediaType.APPLICATION_JSON).content(body("fast", "all providers down")))
				.andExpect(status().isBadGateway())
				.andExpect(jsonPath("$.error.code").value("upstream_error"))
				.andReturn();
		String payload = result.getResponse().getContentAsString();
		assertThat(payload).doesNotContain("mock-key-alpha").doesNotContain("mock-key-beta");
		assertThat(outcome()).isEqualTo("upstream_error");
	}

	@Test
	void streamFailsoverOnlyBeforeTheFirstChunk() {
		alpha.mode(Mode.EMPTY_STREAM);
		Dispatcher.OpenedStream failedOver = dispatcher.openStream(chain(), MAPPER.createObjectNode());
		try {
			assertThat(failedOver.fallback()).isTrue();
			assertThat(failedOver.provider()).isEqualTo("beta");
			assertThat(alpha.streamCalls()).isEqualTo(3);
			assertThat(beta.streamCalls()).isEqualTo(1);
		}
		finally {
			failedOver.handle().close();
		}
		alpha.reset();
		beta.reset();
		dispatcher.resetState();
		Dispatcher.OpenedStream opened = dispatcher.openStream(chain(), MAPPER.createObjectNode());
		try {
			assertThat(opened.provider()).isEqualTo("alpha");
			assertThat(opened.fallback()).isFalse();
			assertThat(beta.streamCalls()).isZero();
		}
		finally {
			opened.handle().close();
		}
	}

	@Test
	void completionCarriesPricedHeadersAndAStreamEndsWithDone() throws Exception {
		MvcResult completed = send(SEARCH, body("fast", "phase4 header check"));
		assertThat(completed.getResponse().getHeader("x-prism-provider")).isEqualTo("alpha");
		assertThat(completed.getResponse().getHeader("x-prism-cache")).isEqualTo("miss");
		assertThat(completed.getResponse().getHeader("x-prism-fallback")).isEqualTo("false");
		assertThat(completed.getResponse().getHeader("x-prism-cost-usd")).isEqualTo("0.00000195");
		assertThat(completed.getResponse().getHeader("x-prism-cost-usd")).doesNotContain("E");
		assertThat(MAPPER.readTree(completed.getResponse().getContentAsString()).path("usage").path("prompt_tokens").asInt())
				.isEqualTo(5);

		MvcResult streamed = send(SEARCH, body("fast", "phase4 stream check", true));
		assertThat(streamed.getResponse().getContentType()).contains("text/event-stream");
		assertThat(streamed.getResponse().getHeader("Cache-Control")).contains("no-cache");
		assertThat(streamed.getResponse().getHeader("X-Accel-Buffering")).isEqualTo("no");
		String events = streamed.getResponse().getContentAsString();
		assertThat(events).contains("data: ").contains("data: [DONE]");
		assertThat(events.indexOf(": prism-cost-usd=")).isLessThan(events.indexOf("data: [DONE]"));
		assertThat(jdbc.queryForObject("SELECT count(*) FROM request_logs WHERE outcome = 'completed'", Integer.class)).isEqualTo(1);
	}

	@Test
	void autoProofRoutesToSmart() throws Exception {
		MvcResult result = send(RESEARCH, body("auto", "Prove that the square root of 2 is irrational."));
		assertThat(result.getResponse().getHeader("x-prism-routed-to")).isEqualTo("smart");
		assertThat(MAPPER.readTree(result.getResponse().getContentAsString()).path("model").asString()).isEqualTo("alpha-large");
	}

	@Test
	void exactRepeatIsACacheHit() throws Exception {
		String prompt = body("fast", "phase4 exact cache sentence");
		send(SEARCH, prompt);
		MvcResult again = send(SEARCH, prompt);
		assertThat(again.getResponse().getHeader("x-prism-cache")).isEqualTo("hit");
		assertThat(again.getResponse().getHeader("x-prism-provider")).isEqualTo("cache");
		assertThat(again.getResponse().getHeader("x-prism-cost-usd")).isEqualTo("0.00000000");
		assertThat(alpha.calls()).isEqualTo(1);
	}

	@Test
	void paraphraseHitsOnlyWithTheOnnxEmbedderAndUnrelatedTextMisses() {
		CacheScope stored = semanticCache.buildScope(SEARCH, "fast", conversation("user", "How do I reset my password on the dashboard?"));
		semanticCache.store(stored, storedBody(), 4, 8);
		CacheScope unrelated = semanticCache.buildScope(SEARCH, "fast", conversation("user", "Compare TCP and UDP for game servers."));
		assertThat(semanticCache.lookup(unrelated, 0.92)).isEmpty();
		Assumptions.assumeTrue("onnx-minilm".equals(embedder.name()), "ONNX model is not loaded");
		CacheScope paraphrase = semanticCache.buildScope(SEARCH, "fast",
				conversation("user", "What are the steps to reset my dashboard password?"));
		assertThat(semanticCache.lookup(paraphrase, 0.92)).isPresent();
	}

	@Test
	void otherKeyModelSystemPromptAndPrefixDoNotCollide() {
		JsonNode shared = conversation("user", "What is the refund policy for annual plans?");
		semanticCache.store(semanticCache.buildScope(SEARCH, "fast", shared), storedBody(), 6, 4);
		assertThat(semanticCache.lookup(semanticCache.buildScope(FREE, "fast", shared), 0.1)).isEmpty();
		assertThat(semanticCache.lookup(semanticCache.buildScope(SEARCH, "smart", shared), 0.1)).isEmpty();
		JsonNode otherSystem = conversation("system", "You are a weather bot.", "user", "What is the refund policy for annual plans?");
		assertThat(semanticCache.lookup(semanticCache.buildScope(SEARCH, "fast", otherSystem), 0.1)).isEmpty();
		JsonNode otherPrefix = conversation("user", "Earlier we discussed shipping.", "assistant", "Noted.", "user",
				"What is the refund policy for annual plans?");
		assertThat(semanticCache.lookup(semanticCache.buildScope(SEARCH, "fast", otherPrefix), 0.1)).isEmpty();
		assertThat(semanticCache.lookup(semanticCache.buildScope(SEARCH, "fast", shared), 0.1)).isPresent();
	}

	@Test
	void ttlExpiryDropsTheEntryAndTheThresholdBoundaryIsInclusive() {
		MutableClock clock = new MutableClock(Instant.parse("2026-06-01T00:00:00Z"));
		PrismSettings settings = new PrismSettings();
		settings.setCacheTtl(Duration.ofMinutes(1));
		float[] anchor = { 1f, 0f };
		float[] neighbor = { 0.6f, 0.8f };
		double score = (double) anchor[0] * neighbor[0] + (double) anchor[1] * neighbor[1];
		SemanticCache cache = new SemanticCache(jdbc, new FixedEmbedder(anchor, neighbor), clock, settings);
		CacheScope anchorScope = cache.buildScope(SEARCH, "fast", conversation("user", "anchor"));
		cache.store(anchorScope, storedBody(), 1, 1);
		assertThat(cache.lookup(anchorScope, 0.99)).isPresent();
		clock.advance(Duration.ofMinutes(1));
		assertThat(cache.lookup(anchorScope, 0.99)).isEmpty();

		cache.store(cache.buildScope(SEARCH, "fast", conversation("user", "anchor")), storedBody(), 1, 1);
		CacheScope boundary = cache.buildScope(SEARCH, "fast", conversation("user", "boundary"));
		Optional<CacheHit> atThreshold = cache.lookup(boundary, score);
		Optional<CacheHit> underThreshold = cache.lookup(boundary, Math.nextUp(score));
		assertThat(atThreshold).isPresent();
		assertThat(underThreshold).isEmpty();
	}

	@Test
	void eachErrorCaseWritesALogRow() throws Exception {
		mockMvc.perform(post("/v1/chat/completions").header("Authorization", "Bearer not-a-real-key")
				.contentType(MediaType.APPLICATION_JSON).content(body("fast", "hello")))
				.andExpect(status().isUnauthorized());
		assertThat(countOutcome("rejected_auth")).isEqualTo(1);

		mockMvc.perform(post("/v1/chat/completions").header("Authorization", "Bearer " + SEARCH)
				.contentType(MediaType.APPLICATION_JSON).content(body("smart", "hello")))
				.andExpect(status().isForbidden());
		assertThat(countOutcome("rejected_allowlist")).isEqualTo(1);

		mockMvc.perform(post("/v1/chat/completions").header("Authorization", "Bearer " + SEARCH)
				.contentType(MediaType.APPLICATION_JSON).content(body("no-such-model-xyz", "hello")))
				.andExpect(status().isNotFound());
		assertThat(countOutcome("rejected_not_found")).isEqualTo(1);

		mockMvc.perform(post("/v1/chat/completions").header("Authorization", "Bearer " + SEARCH)
				.contentType(MediaType.APPLICATION_JSON).content("{\"model\":\"fast\",\"messages\":[]}"))
				.andExpect(status().isBadRequest());
		assertThat(countOutcome("rejected_request")).isEqualTo(1);

		insertKey(ONE, new BigDecimal("10.00000000"), 1, false, null);
		send(ONE, body("fast", "first"));
		mockMvc.perform(post("/v1/chat/completions").header("Authorization", "Bearer " + ONE)
				.contentType(MediaType.APPLICATION_JSON).content(body("fast", "second")))
				.andExpect(status().isTooManyRequests());
		assertThat(countOutcome("rejected_rate_limit")).isEqualTo(1);

		mockMvc.perform(post("/v1/chat/completions").header("Authorization", "Bearer " + BUDGET)
				.contentType(MediaType.APPLICATION_JSON).content(body("fast", "over budget")))
				.andExpect(status().isPaymentRequired());
		assertThat(countOutcome("rejected_budget")).isEqualTo(1);
	}

	@Test
	void loggedCostsMatchUsageAndBudgetConsumption() throws Exception {
		insertKey(LEDGER, new BigDecimal("10.00000000"), 100, true, 0.99);
		String prompt = body("fast", "phase4 ledger sentence");
		send(LEDGER, prompt);
		send(LEDGER, prompt);
		mockMvc.perform(post("/v1/chat/completions").header("Authorization", "Bearer " + LEDGER)
				.contentType(MediaType.APPLICATION_JSON).content(body("missing-model", "nope")))
				.andExpect(status().isNotFound());

		BigDecimal logged = jdbc.queryForObject("SELECT COALESCE(SUM(cost_usd), 0) FROM request_logs WHERE virtual_key = ?",
				BigDecimal.class, LEDGER);
		BigDecimal usage = jdbc.queryForObject("SELECT cost_usd FROM usage_periods WHERE virtual_key = ?", BigDecimal.class, LEDGER);
		BigDecimal reserved = jdbc.queryForObject("SELECT reserved_usd FROM usage_periods WHERE virtual_key = ?", BigDecimal.class,
				LEDGER);
		BigDecimal budget = jdbc.queryForObject("SELECT monthly_budget_usd FROM virtual_keys WHERE virtual_key = ?",
				BigDecimal.class, LEDGER);
		BigDecimal consumption = usage.add(reserved);
		assertThat(logged).isEqualByComparingTo(new BigDecimal("0.00000195"));
		assertThat(usage).isEqualByComparingTo(logged);
		assertThat(consumption).isEqualByComparingTo(usage);
		assertThat(reserved).isEqualByComparingTo("0");
		assertThat(budget.subtract(consumption)).isEqualByComparingTo(new BigDecimal("9.99999805"));
	}

	private MvcResult send(String key, String payload) throws Exception {
		return mockMvc.perform(post("/v1/chat/completions").header("Authorization", "Bearer " + key)
				.contentType(MediaType.APPLICATION_JSON).content(payload)).andExpect(status().isOk()).andReturn();
	}

	private static String body(String model, String prompt) {
		return body(model, prompt, false);
	}

	private static String body(String model, String prompt, boolean stream) {
		String flag = stream ? ",\"stream\":true" : "";
		return "{\"model\":\"" + model + "\"" + flag + ",\"messages\":[{\"role\":\"user\",\"content\":\"" + prompt + "\"}]}";
	}

	private static java.util.List<String> chain() {
		return java.util.List.of("alpha-small", "beta-small");
	}

	private String outcome() {
		return jdbc.queryForObject("SELECT outcome FROM request_logs", String.class);
	}

	private int countOutcome(String outcome) {
		return jdbc.queryForObject("SELECT count(*) FROM request_logs WHERE outcome = ?", Integer.class, outcome);
	}

	private static JsonNode conversation(String... roleThenContent) {
		ArrayNode messages = MAPPER.createArrayNode();
		for (int i = 0; i < roleThenContent.length; i += 2) {
			messages.addObject().put("role", roleThenContent[i]).put("content", roleThenContent[i + 1]);
		}
		return messages;
	}

	private static JsonNode storedBody() {
		ObjectNode root = MAPPER.createObjectNode();
		root.put("id", "chatcmpl-stored");
		root.put("object", "chat.completion");
		root.put("model", "alpha-small");
		root.putArray("choices").addObject().putObject("message").put("role", "assistant").put("content", "ok");
		return root;
	}

	private void insertKey(String key, BigDecimal budget, int rpm, boolean cache, Double threshold) {
		jdbc.update(connection -> {
			PreparedStatement statement = connection.prepareStatement("""
					INSERT INTO virtual_keys (
					    virtual_key, team, monthly_budget_usd, requests_per_minute, tokens_per_minute,
					    model_allowlist, cache_enabled, cache_similarity_threshold
					) VALUES (?, 'phase4', ?, ?, 0, ?, ?, ?)
					ON CONFLICT (virtual_key) DO UPDATE SET
					    monthly_budget_usd = EXCLUDED.monthly_budget_usd,
					    requests_per_minute = EXCLUDED.requests_per_minute,
					    cache_enabled = EXCLUDED.cache_enabled,
					    cache_similarity_threshold = EXCLUDED.cache_similarity_threshold
					""");
			statement.setString(1, key);
			statement.setBigDecimal(2, budget);
			statement.setInt(3, rpm);
			statement.setArray(4, connection.createArrayOf("text", new String[] { "fast" }));
			statement.setBoolean(5, cache);
			if (threshold == null) {
				statement.setNull(6, java.sql.Types.DOUBLE);
			}
			else {
				statement.setDouble(6, threshold);
			}
			return statement;
		});
	}

	@TestConfiguration
	static class Fakes {

		@Bean
		ScriptedProvider alpha() {
			return new ScriptedProvider("alpha");
		}

		@Bean
		ScriptedProvider beta() {
			return new ScriptedProvider("beta");
		}

	}

	private static final class MutableClock extends Clock {

		private Instant now;

		private MutableClock(Instant now) {
			this.now = now;
		}

		private void advance(Duration duration) {
			now = now.plus(duration);
		}

		@Override
		public ZoneId getZone() {
			return ZoneId.of("UTC");
		}

		@Override
		public Clock withZone(ZoneId zone) {
			return this;
		}

		@Override
		public Instant instant() {
			return now;
		}

	}

	private static final class FixedEmbedder implements Embedder {

		private final float[] anchor;

		private final float[] neighbor;

		private FixedEmbedder(float[] anchor, float[] neighbor) {
			this.anchor = anchor;
			this.neighbor = neighbor;
		}

		@Override
		public String name() {
			return "fixed";
		}

		@Override
		public float[] embed(String text) {
			return "boundary".equals(text) ? neighbor.clone() : anchor.clone();
		}

	}

}

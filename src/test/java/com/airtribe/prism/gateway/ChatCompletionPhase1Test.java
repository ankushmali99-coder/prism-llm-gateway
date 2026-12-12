package com.airtribe.prism.gateway;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import com.airtribe.prism.gateway.dispatch.Dispatcher;
import com.airtribe.prism.gateway.money.CostFormatter;
import com.airtribe.prism.gateway.money.TokenCost;
import com.sun.net.httpserver.HttpServer;

@SpringBootTest
@AutoConfigureMockMvc
class ChatCompletionPhase1Test {

	private static final String SEARCH = "prism-sk-search-1a2b3c";

	private static final String FREE = "prism-sk-free-7g8h9i";

	private static final String BUDGET = "prism-sk-budget-demo-0j1k2l";

	private static final AtomicReference<String> ALPHA_MODE = new AtomicReference<>("ok");

	private static final AtomicInteger ALPHA_CALLS = new AtomicInteger();

	private static HttpServer alpha;

	private static HttpServer beta;

	private static ExecutorService executors;

	@Autowired
	private MockMvc mockMvc;

	@Autowired
	private JdbcTemplate jdbc;

	@Autowired
	private Dispatcher dispatcher;

	@BeforeAll
	static void startProviders() throws Exception {
		if (alpha != null) {
			return;
		}
		executors = Executors.newCachedThreadPool(task -> {
			Thread thread = new Thread(task);
			thread.setDaemon(true);
			return thread;
		});
		alpha = provider("alpha", "mock-key-alpha", ALPHA_MODE, ALPHA_CALLS);
		beta = provider("beta", "mock-key-beta", new AtomicReference<>("ok"), new AtomicInteger());
	}

	@AfterAll
	static void stopProviders() {
		alpha.stop(0);
		beta.stop(0);
		executors.shutdownNow();
	}

	@DynamicPropertySource
	static void providerUrls(DynamicPropertyRegistry registry) throws Exception {
		startProviders();
		registry.add("prism.provider-overrides.alpha.base-url",
				() -> "http://127.0.0.1:" + alpha.getAddress().getPort() + "/v1");
		registry.add("prism.provider-overrides.beta.base-url",
				() -> "http://127.0.0.1:" + beta.getAddress().getPort() + "/v1");
		registry.add("prism.retry-jitter", () -> "false");
	}

	@BeforeEach
	void resetState() {
		ALPHA_MODE.set("ok");
		ALPHA_CALLS.set(0);
		dispatcher.resetState();
		jdbc.update("DELETE FROM request_logs");
		jdbc.update("DELETE FROM rate_limit_windows");
		jdbc.update("DELETE FROM usage_periods");
		jdbc.update("DELETE FROM cache_entries");
	}

	@Test
	void fastCompletionUsesAlphaAndThePricedCost() throws Exception {
		String body = """
				{"model":"fast","messages":[{"role":"user","content":"What is a queue?"}]}
				""";
		mockMvc.perform(post("/v1/chat/completions").header("Authorization", "Bearer " + SEARCH)
				.contentType(MediaType.APPLICATION_JSON).content(body))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.object").value("chat.completion"))
				.andExpect(jsonPath("$.model").value("alpha-small"))
				.andExpect(jsonPath("$.choices[0].message.role").value("assistant"))
				.andExpect(jsonPath("$.usage.prompt_tokens").value(5))
				.andExpect(jsonPath("$.usage.completion_tokens").value(22))
				.andExpect(header().string("x-prism-provider", "alpha"))
				.andExpect(header().string("x-prism-cache", "miss"))
				.andExpect(header().string("x-prism-fallback", "false"))
				.andExpect(header().string("x-prism-cost-usd", "0.00001395"));
		assertThat(jdbc.queryForObject("SELECT count(*) FROM request_logs", Integer.class)).isEqualTo(1);
		assertThat(jdbc.queryForObject("SELECT cost_usd FROM request_logs", BigDecimal.class)).isEqualByComparingTo("0.00001395");
		assertThat(CostFormatter.format(TokenCost.of(5, 22, new BigDecimal("0.15"), new BigDecimal("0.60"))))
				.isEqualTo("0.00001395");
	}

	@Test
	void rejectionsAreDistinctAndLogged() throws Exception {
		send(BUDGET, "fast").andExpect(status().isPaymentRequired())
				.andExpect(jsonPath("$.error.code").value("budget_exceeded"))
				.andExpect(header().string("x-prism-cost-usd", "0.00000000"));
		assertThat(ALPHA_CALLS.get()).isZero();

		send("missing-key", "fast").andExpect(status().isUnauthorized())
				.andExpect(jsonPath("$.error.code").value("authentication_error"));
		send(FREE, "smart").andExpect(status().isForbidden())
				.andExpect(jsonPath("$.error.code").value("model_not_allowed"))
				.andExpect(jsonPath("$.error.message").value(org.hamcrest.Matchers.containsString("Allowed models: fast")));
		send(SEARCH, "no-such-model").andExpect(status().isNotFound())
				.andExpect(jsonPath("$.error.code").value("not_found_error"));

		assertThat(jdbc.queryForObject(
				"SELECT count(*) FROM request_logs WHERE outcome = 'rejected_budget'", Integer.class)).isEqualTo(1);
		assertThat(jdbc.queryForObject(
				"SELECT count(*) FROM request_logs WHERE outcome = 'rejected_auth'", Integer.class)).isEqualTo(1);
		assertThat(jdbc.queryForObject(
				"SELECT count(*) FROM request_logs WHERE outcome = 'rejected_allowlist'", Integer.class)).isEqualTo(1);
		assertThat(jdbc.queryForObject(
				"SELECT count(*) FROM request_logs WHERE outcome = 'rejected_not_found'", Integer.class)).isEqualTo(1);
	}

	@Test
	void eleventhFreeTierRequestIsRateLimited() throws Exception {
		for (int i = 0; i < 10; i++) {
			send(FREE, "fast").andExpect(status().isOk());
		}
		send(FREE, "fast").andExpect(status().isTooManyRequests())
				.andExpect(jsonPath("$.error.code").value("rate_limit_exceeded"))
				.andExpect(header().exists("Retry-After"));
		assertThat(jdbc.queryForObject(
				"SELECT count(*) FROM request_logs WHERE error_code = 'rate_limit_exceeded'", Integer.class)).isEqualTo(1);
	}

	@Test
	void downPrimaryFallsBackToBeta() throws Exception {
		ALPHA_MODE.set("down");
		send(SEARCH, "fast").andExpect(status().isOk())
				.andExpect(jsonPath("$.model").value("beta-small"))
				.andExpect(header().string("x-prism-provider", "beta"))
				.andExpect(header().string("x-prism-fallback", "true"))
				.andExpect(header().string("x-prism-cache", "miss"));
		assertThat(jdbc.queryForObject("SELECT fallback FROM request_logs", Boolean.class)).isTrue();
		ALPHA_MODE.set("ok");
	}

	private org.springframework.test.web.servlet.ResultActions send(String key, String model) throws Exception {
		return mockMvc.perform(post("/v1/chat/completions").header("Authorization", "Bearer " + key)
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"model\":\"" + model + "\",\"messages\":[{\"role\":\"user\",\"content\":\"hello\"}]}"));
	}

	private static HttpServer provider(String name, String apiKey, AtomicReference<String> mode, AtomicInteger calls)
			throws Exception {
		HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		server.setExecutor(executors);
		server.createContext("/v1/chat/completions", exchange -> {
			calls.incrementAndGet();
			byte[] raw = exchange.getRequestBody().readAllBytes();
			String auth = exchange.getRequestHeaders().getFirst("Authorization");
			int status = 200;
			byte[] response;
			if (auth == null || !auth.equals("Bearer " + apiKey)) {
				status = 401;
				response = error("authentication_error");
			}
			else if ("down".equals(mode.get())) {
				status = 503;
				response = error("server_error");
			}
			else if (!new String(raw, StandardCharsets.UTF_8).contains("\"" + name + "-")) {
				status = 404;
				response = error("not_found_error");
			}
			else {
				response = ("""
						{"id":"chatcmpl-test","object":"chat.completion","created":1,"model":"%s-small","choices":[{"index":0,"message":{"role":"assistant","content":"ok"},"finish_reason":"stop"}],"usage":{"prompt_tokens":5,"completion_tokens":22,"total_tokens":27}}
						""".formatted(name)).getBytes(StandardCharsets.UTF_8);
			}
			exchange.getResponseHeaders().add("Content-Type", "application/json");
			exchange.sendResponseHeaders(status, response.length);
			exchange.getResponseBody().write(response);
			exchange.close();
		});
		server.start();
		return server;
	}

	private static byte[] error(String code) {
		return ("{\"error\":{\"message\":\"no\",\"type\":\"" + code + "\",\"code\":\"" + code + "\"}}")
				.getBytes(StandardCharsets.UTF_8);
	}

}

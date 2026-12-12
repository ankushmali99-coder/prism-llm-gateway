package com.airtribe.prism.gateway;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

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
import com.sun.net.httpserver.HttpServer;

@SpringBootTest
@AutoConfigureMockMvc
class ChatCompletionPhase2Test {

	private static final String SEARCH = "prism-sk-search-1a2b3c";

	private static final String FREE = "prism-sk-free-7g8h9i";

	private static final String RESEARCH = "prism-sk-research-4d5e6f";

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
		alpha = provider("alpha");
		beta = provider("beta");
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
		ALPHA_CALLS.set(0);
		dispatcher.resetState();
		jdbc.update("DELETE FROM request_logs");
		jdbc.update("DELETE FROM rate_limit_windows");
		jdbc.update("DELETE FROM usage_periods");
		jdbc.update("DELETE FROM cache_entries");
	}

	@Test
	void identicalRepeatHitsAndAnotherKeyMisses() throws Exception {
		String body = body("fast", "How do I reset my password on the dashboard?");
		send(SEARCH, body).andExpect(status().isOk())
				.andExpect(header().string("x-prism-cache", "miss"))
				.andExpect(header().string("x-prism-provider", "alpha"));
		send(SEARCH, body).andExpect(status().isOk())
				.andExpect(header().string("x-prism-cache", "hit"))
				.andExpect(header().string("x-prism-provider", "cache"))
				.andExpect(header().string("x-prism-fallback", "false"))
				.andExpect(header().string("x-prism-cost-usd", "0.00000000"))
				.andExpect(jsonPath("$.model").value("alpha-small"));
		assertThat(ALPHA_CALLS).hasValue(1);
		assertThat(jdbc.queryForObject(
				"SELECT cache_hits FROM usage_periods WHERE virtual_key = ?", Integer.class, SEARCH)).isEqualTo(1);
		assertThat(jdbc.queryForObject(
				"SELECT count(*) FROM request_logs WHERE outcome = 'cache_hit'", Integer.class)).isEqualTo(1);

		send(FREE, body).andExpect(status().isOk())
				.andExpect(header().string("x-prism-cache", "miss"))
				.andExpect(header().string("x-prism-provider", "alpha"));
		assertThat(ALPHA_CALLS).hasValue(2);
	}

	@Test
	void autoRoutesAProofToSmartAndALongLookupToFast() throws Exception {
		send(RESEARCH, body("auto", "Prove that the square root of 2 is irrational.")).andExpect(status().isOk())
				.andExpect(jsonPath("$.model").value("alpha-large"))
				.andExpect(header().string("x-prism-routed-to", "smart"))
				.andExpect(header().string("x-prism-provider", "alpha"))
				.andExpect(header().string("x-prism-cache", "miss"));
		assertThat(jdbc.queryForObject("SELECT routed_tier FROM request_logs", String.class)).isEqualTo("smart");
		assertThat(jdbc.queryForObject("SELECT routed_reason FROM request_logs", String.class)).contains("reasoning:prove");

		String roster = "Here is our on-call roster for the next two weeks: Monday - Priya, Tuesday - Chen, Wednesday - Amara, Thursday - Diego, Friday - Fatima, Saturday - Lukas, Sunday - Mei, next Monday - Tom, next Tuesday - Sara, next Wednesday - Ravi, next Thursday - Ana, next Friday - Kofi, next Saturday - Elif, next Sunday - Jonas. Who is on call this Thursday?";
		send(RESEARCH, body("auto", roster)).andExpect(status().isOk())
				.andExpect(jsonPath("$.model").value("alpha-small"))
				.andExpect(header().string("x-prism-routed-to", "fast"))
				.andExpect(header().string("x-prism-provider", "alpha"));
		assertThat(ALPHA_CALLS).hasValue(2);
	}

	private org.springframework.test.web.servlet.ResultActions send(String key, String body) throws Exception {
		return mockMvc.perform(post("/v1/chat/completions").header("Authorization", "Bearer " + key)
				.contentType(MediaType.APPLICATION_JSON).content(body));
	}

	private static String body(String model, String prompt) {
		String escaped = prompt.replace("\\", "\\\\").replace("\"", "\\\"");
		return "{\"model\":\"" + model + "\",\"messages\":[{\"role\":\"user\",\"content\":\"" + escaped + "\"}]}";
	}

	private static HttpServer provider(String name) throws Exception {
		HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		server.setExecutor(executors);
		server.createContext("/v1/chat/completions", exchange -> {
			if ("alpha".equals(name)) {
				ALPHA_CALLS.incrementAndGet();
			}
			byte[] raw = exchange.getRequestBody().readAllBytes();
			String payload = new String(raw, StandardCharsets.UTF_8);
			int status = payload.contains("\"" + name + "-") ? 200 : 404;
			String model = payload.contains(name + "-large") ? name + "-large" : name + "-small";
			byte[] response = status == 200
					? ("""
							{"id":"chatcmpl-test","object":"chat.completion","created":1,"model":"%s","choices":[{"index":0,"message":{"role":"assistant","content":"ok"},"finish_reason":"stop"}],"usage":{"prompt_tokens":5,"completion_tokens":22,"total_tokens":27}}
							""".formatted(model)).getBytes(StandardCharsets.UTF_8)
					: "{\"error\":{\"message\":\"no\",\"type\":\"not_found_error\",\"code\":\"not_found_error\"}}"
							.getBytes(StandardCharsets.UTF_8);
			exchange.getResponseHeaders().add("Content-Type", "application/json");
			exchange.sendResponseHeaders(status, response.length);
			exchange.getResponseBody().write(response);
			exchange.close();
		});
		server.start();
		return server;
	}

}

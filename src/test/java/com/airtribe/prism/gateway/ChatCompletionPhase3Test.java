package com.airtribe.prism.gateway;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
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
import org.springframework.test.web.servlet.MvcResult;

import com.airtribe.prism.gateway.dispatch.Dispatcher;
import com.airtribe.prism.gateway.money.CostFormatter;
import com.airtribe.prism.gateway.money.TokenCost;
import com.sun.net.httpserver.HttpServer;

@SpringBootTest
@AutoConfigureMockMvc
class ChatCompletionPhase3Test {

	private static final String SEARCH = "prism-sk-search-1a2b3c";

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
		alpha = provider("alpha", ALPHA_MODE, ALPHA_CALLS);
		beta = provider("beta", new AtomicReference<>("ok"), new AtomicInteger());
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
	void streamForwardsChunksAndBillsTheProviderUsage() throws Exception {
		MvcResult result = send(SEARCH, streamBody("hello stream", false));
		String body = result.getResponse().getContentAsString();
		int comment = body.indexOf(": prism-cost-usd=0.00001395");
		int done = body.indexOf("data: [DONE]");
		assertThat(result.getResponse().getContentType()).contains("text/event-stream");
		assertThat(result.getResponse().getHeader("x-prism-provider")).isEqualTo("alpha");
		assertThat(result.getResponse().getHeader("x-prism-cache")).isEqualTo("miss");
		assertThat(result.getResponse().getHeader("x-prism-fallback")).isEqualTo("false");
		assertThat(result.getResponse().getHeader("x-prism-cost-estimated")).isEqualTo("true");
		assertThat(result.getResponse().getHeader("Cache-Control")).contains("no-cache");
		assertThat(result.getResponse().getHeader("X-Accel-Buffering")).isEqualTo("no");
		assertThat(result.getResponse().getHeader("x-prism-cost-usd"))
				.isEqualTo(CostFormatter.format(TokenCost.of(2, 64, new BigDecimal("0.15"), new BigDecimal("0.60"))));
		assertThat(body).contains("data: ");
		assertThat(body).doesNotContain("prompt_tokens");
		assertThat(comment).isGreaterThanOrEqualTo(0);
		assertThat(done).isGreaterThan(comment);
		assertThat(jdbc.queryForObject("SELECT outcome FROM request_logs", String.class)).isEqualTo("completed");
		assertThat(jdbc.queryForObject("SELECT prompt_tokens FROM request_logs", Long.class)).isEqualTo(5L);
		assertThat(jdbc.queryForObject("SELECT completion_tokens FROM request_logs", Long.class)).isEqualTo(22L);
		assertThat(jdbc.queryForObject("SELECT cost_usd FROM request_logs", BigDecimal.class)).isEqualByComparingTo("0.00001395");
		assertThat(jdbc.queryForObject("SELECT cost_usd FROM usage_periods WHERE virtual_key = ?", BigDecimal.class, SEARCH))
				.isEqualByComparingTo("0.00001395");
		assertThat(jdbc.queryForObject("SELECT reserved_usd FROM usage_periods WHERE virtual_key = ?", BigDecimal.class, SEARCH))
				.isEqualByComparingTo("0");
	}

	@Test
	void includeUsageForwardsTheFinalUsageObject() throws Exception {
		MvcResult result = send(SEARCH, streamBody("hello usage", true));
		assertThat(result.getResponse().getContentAsString()).contains("\"prompt_tokens\":5");
	}

	@Test
	void cacheHitReplaysWithoutAnotherProviderCall() throws Exception {
		send(SEARCH, "{\"model\":\"fast\",\"messages\":[{\"role\":\"user\",\"content\":\"cache the stream\"}]}");
		assertThat(ALPHA_CALLS).hasValue(1);
		MvcResult streamed = send(SEARCH, streamBody("cache the stream", false));
		assertThat(ALPHA_CALLS).hasValue(1);
		assertThat(streamed.getResponse().getHeader("x-prism-cache")).isEqualTo("hit");
		assertThat(streamed.getResponse().getHeader("x-prism-provider")).isEqualTo("cache");
		assertThat(streamed.getResponse().getHeader("x-prism-cost-usd")).isEqualTo("0.00000000");
		assertThat(streamed.getResponse().getHeader("x-prism-cost-estimated")).isEqualTo("false");
		assertThat(streamed.getResponse().getContentAsString()).contains("data: [DONE]");
		assertThat(jdbc.queryForObject("SELECT count(*) FROM request_logs WHERE outcome = 'cache_hit'", Integer.class)).isEqualTo(1);
	}

	@Test
	void downPrimaryFallsBackBeforeTheFirstChunk() throws Exception {
		ALPHA_MODE.set("down");
		MvcResult result = send(SEARCH, streamBody("hello fallback", false));
		assertThat(result.getResponse().getHeader("x-prism-provider")).isEqualTo("beta");
		assertThat(result.getResponse().getHeader("x-prism-fallback")).isEqualTo("true");
		assertThat(result.getResponse().getContentAsString()).contains("data: [DONE]");
	}

	private MvcResult send(String key, String body) throws Exception {
		return mockMvc.perform(post("/v1/chat/completions").header("Authorization", "Bearer " + key)
				.contentType(MediaType.APPLICATION_JSON).content(body))
				.andExpect(status().isOk())
				.andExpect(header().exists("x-prism-provider"))
				.andReturn();
	}

	private static String streamBody(String prompt, boolean includeUsage) {
		String options = includeUsage ? ",\"stream_options\":{\"include_usage\":true}" : "";
		return "{\"model\":\"fast\",\"stream\":true" + options
				+ ",\"messages\":[{\"role\":\"user\",\"content\":\"" + prompt + "\"}]}";
	}

	private static HttpServer provider(String name, AtomicReference<String> mode, AtomicInteger calls) throws Exception {
		HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		server.setExecutor(executors);
		server.createContext("/v1/chat/completions", exchange -> {
			if ("alpha".equals(name)) {
				calls.incrementAndGet();
			}
			byte[] raw = exchange.getRequestBody().readAllBytes();
			String payload = new String(raw, StandardCharsets.UTF_8);
			byte[] response;
			String type = "application/json";
			int status = 200;
			if ("down".equals(mode.get())) {
				status = 503;
				response = "{\"error\":{\"message\":\"down\"}}".getBytes(StandardCharsets.UTF_8);
			}
			else if (!payload.contains("\"" + name + "-")) {
				status = 404;
				response = "{\"error\":{\"message\":\"missing\"}}".getBytes(StandardCharsets.UTF_8);
			}
			else if (payload.contains("\"stream\":true")) {
				type = "text/event-stream";
				response = ("""
						data: {"choices":[{"delta":{"content":"Hello "}}]}

						data: {"choices":[{"delta":{"content":"world"},"finish_reason":"stop"}],"usage":{"prompt_tokens":5,"completion_tokens":22,"total_tokens":27}}

						data: [DONE]

						""").getBytes(StandardCharsets.UTF_8);
			}
			else {
				response = ("""
						{"id":"chatcmpl-test","object":"chat.completion","created":1,"model":"%s-small","choices":[{"index":0,"message":{"role":"assistant","content":"ok"},"finish_reason":"stop"}],"usage":{"prompt_tokens":5,"completion_tokens":22,"total_tokens":27}}
						""".formatted(name)).getBytes(StandardCharsets.UTF_8);
			}
			exchange.getResponseHeaders().add("Content-Type", type);
			exchange.sendResponseHeaders(status, response.length);
			exchange.getResponseBody().write(response);
			exchange.close();
		});
		server.start();
		return server;
	}

}

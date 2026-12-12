package com.airtribe.prism.gateway;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.net.URI;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import com.airtribe.prism.gateway.client.UpstreamTransport;
import com.airtribe.prism.gateway.dto.UpstreamResponse;

import tools.jackson.databind.JsonNode;

@SpringBootTest
@AutoConfigureMockMvc
@Import(GatewayBehaviorTest.StubTransport.class)
class GatewayBehaviorTest {

	private static final byte[] UPSTREAM_BODY = """
			{"id":"chatcmpl-test","object":"chat.completion"}
			""".getBytes();

	@Autowired
	private MockMvc mockMvc;

	@Autowired
	private RecordingTransport transport;

	@BeforeEach
	void setUp() {
		transport.calls.clear();
	}

	@Test
	void statusListsProvidersWithoutSecrets() throws Exception {
		mockMvc.perform(get("/api/v1/status"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.name").value("prism-llm-gateway"))
			.andExpect(jsonPath("$.defaultProvider").value("openai"))
			.andExpect(jsonPath("$.providers[?(@.id == 'openai')].configured").value(contains(false)))
			.andExpect(jsonPath("$.providers[?(@.id == 'ollama')].configured").value(contains(true)))
			.andExpect(jsonPath("$.providers[?(@.id == 'openai')].apiKey").doesNotExist());
	}

	@Test
	void rootMatchesStatus() throws Exception {
		mockMvc.perform(get("/")).andExpect(status().isOk()).andExpect(jsonPath("$.name").value("prism-llm-gateway"));
	}

	@Test
	void healthIsUpAndEnvIsHidden() throws Exception {
		mockMvc.perform(get("/actuator/health")).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("UP"));
		mockMvc.perform(get("/actuator/env")).andExpect(status().isNotFound());
	}

	@Test
	void openaiWithoutKeyDoesNotCallUpstream() throws Exception {
		mockMvc.perform(post("/api/v1/chat/completions").contentType(MediaType.APPLICATION_JSON)
			.content("""
					{"model":"gpt-4o-mini","messages":[{"role":"user","content":"hi"}]}
					"""))
			.andExpect(status().isServiceUnavailable())
			.andExpect(jsonPath("$.error.code").value("provider_not_configured"));
		assertThat(transport.calls).isEmpty();
	}

	@Test
	void ollamaIsForwardedWithoutAKey() throws Exception {
		mockMvc.perform(post("/api/v1/chat/completions").contentType(MediaType.APPLICATION_JSON)
			.content("""
					{"provider":"ollama","model":"llama3.1","temperature":0.2,"messages":[{"role":"user","content":"hi"}]}
					"""))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.id").value("chatcmpl-test"));

		assertThat(transport.calls).hasSize(1);
		Call call = transport.calls.get(0);
		assertThat(call.uri()).isEqualTo(URI.create("http://127.0.0.1:11434/v1/chat/completions"));
		assertThat(call.apiKey()).isBlank();
		assertThat(call.body().has("provider")).isFalse();
		assertThat(call.body().path("model").asText()).isEqualTo("llama3.1");
	}

	@Test
	void unknownProviderIsRejected() throws Exception {
		mockMvc.perform(post("/api/v1/chat/completions").contentType(MediaType.APPLICATION_JSON)
			.content("""
					{"provider":"missing","model":"m","messages":[{"role":"user","content":"hi"}]}
					"""))
			.andExpect(status().isNotFound())
			.andExpect(jsonPath("$.error.code").value("unknown_provider"));
		assertThat(transport.calls).isEmpty();
	}

	@Test
	void invalidChatIsRejected() throws Exception {
		mockMvc.perform(post("/api/v1/chat/completions").contentType(MediaType.APPLICATION_JSON).content("""
				{"model":"","messages":[]}
				""")).andExpect(status().isBadRequest()).andExpect(jsonPath("$.error.code").value("invalid_request"));
	}

	@Test
	void streamingIsRejected() throws Exception {
		mockMvc.perform(post("/api/v1/chat/completions").contentType(MediaType.APPLICATION_JSON)
			.content("""
					{"provider":"ollama","model":"llama3.1","stream":true,"messages":[{"role":"user","content":"hi"}]}
					"""))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.error.code").value("streaming_unsupported"));
	}

	@Test
	void crossSiteWriteIsRefused() throws Exception {
		mockMvc.perform(post("/api/v1/chat/completions").header("Sec-Fetch-Site", "cross-site")
			.contentType(MediaType.APPLICATION_JSON)
			.content("""
					{"provider":"ollama","model":"llama3.1","messages":[{"role":"user","content":"hi"}]}
					"""))
			.andExpect(status().isForbidden())
			.andExpect(jsonPath("$.error.code").value("cross_site_refused"));
		assertThat(transport.calls).isEmpty();
	}

	@Test
	void sameOriginWriteReachesTheGateway() throws Exception {
		mockMvc.perform(post("/api/v1/chat/completions").header("Sec-Fetch-Site", "same-origin")
			.contentType(MediaType.APPLICATION_JSON)
			.content("""
					{"model":"gpt-4o-mini","messages":[{"role":"user","content":"hi"}]}
					""")).andExpect(status().isServiceUnavailable());
	}

	@Test
	void crossSiteReadIsAllowed() throws Exception {
		mockMvc.perform(get("/api/v1/status").header("Sec-Fetch-Site", "cross-site")).andExpect(status().isOk());
	}

	@TestConfiguration
	static class StubTransport {

		@Bean
		@Primary
		RecordingTransport recordingTransport() {
			return new RecordingTransport();
		}

	}

	static class RecordingTransport implements UpstreamTransport {

		private final List<Call> calls = new CopyOnWriteArrayList<>();

		@Override
		public UpstreamResponse postJson(URI uri, String apiKey, JsonNode body) {
			calls.add(new Call(uri, apiKey, body.deepCopy()));
			return new UpstreamResponse(200, UPSTREAM_BODY);
		}

	}

	record Call(URI uri, String apiKey, JsonNode body) {
	}

}

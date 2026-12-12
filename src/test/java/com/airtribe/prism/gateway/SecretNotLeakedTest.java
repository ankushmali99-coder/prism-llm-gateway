package com.airtribe.prism.gateway;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.net.URI;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import com.airtribe.prism.gateway.client.UpstreamTransport;
import com.airtribe.prism.gateway.dto.UpstreamResponse;

import tools.jackson.databind.JsonNode;

@SpringBootTest
@AutoConfigureMockMvc
@Import(SecretNotLeakedTest.StubTransport.class)
@TestPropertySource(properties = "prism.gateway.providers.openai.api-key=super-secret-key")
class SecretNotLeakedTest {

	@Autowired
	private MockMvc mockMvc;

	@Autowired
	private CapturingTransport transport;

	@Test
	void statusDoesNotEchoTheApiKey() throws Exception {
		String body = mockMvc.perform(get("/api/v1/status"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.providers[?(@.id == 'openai')].configured").exists())
			.andReturn()
			.getResponse()
			.getContentAsString();
		assertThat(body).doesNotContain("super-secret-key");
		assertThat(body).contains("\"configured\":true");
	}

	@Test
	void chatForwardsTheKeyAndDropsTheProviderField() throws Exception {
		mockMvc.perform(post("/api/v1/chat/completions").contentType(MediaType.APPLICATION_JSON)
			.content("""
					{"provider":"openai","model":"gpt-4o-mini","messages":[{"role":"user","content":"hi"}]}
					"""))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.id").value("chatcmpl-test"));

		assertThat(transport.uri).isEqualTo(URI.create("https://api.openai.com/v1/chat/completions"));
		assertThat(transport.apiKey).isEqualTo("super-secret-key");
		assertThat(transport.body.has("provider")).isFalse();
		assertThat(transport.body.path("messages").get(0).path("content").asText()).isEqualTo("hi");
	}

	@TestConfiguration
	static class StubTransport {

		@Bean
		@Primary
		CapturingTransport capturingTransport() {
			return new CapturingTransport();
		}

	}

	static class CapturingTransport implements UpstreamTransport {

		private URI uri;

		private String apiKey;

		private JsonNode body;

		@Override
		public UpstreamResponse postJson(URI uri, String apiKey, JsonNode body) {
			this.uri = uri;
			this.apiKey = apiKey;
			this.body = body.deepCopy();
			return new UpstreamResponse(200, "{\"id\":\"chatcmpl-test\"}".getBytes());
		}

	}

}

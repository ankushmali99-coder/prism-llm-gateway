package com.airtribe.prism.gateway;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.net.URI;
import java.nio.charset.StandardCharsets;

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
@Import(UnifiedChatCompletionTest.StubTransport.class)
class UnifiedChatCompletionTest {

	@Autowired
	private MockMvc mockMvc;

	@Test
	void providerSelectionEndpointDoesNotUsePrismHeaders() throws Exception {
		mockMvc.perform(post("/api/v1/chat/completions").contentType(MediaType.APPLICATION_JSON).content("""
				{"provider":"ollama","model":"llama3.2","messages":[{"role":"user","content":"hi"}]}
				"""))
				.andExpect(status().isOk())
				.andExpect(header().doesNotExist("x-prism-provider"))
				.andExpect(header().doesNotExist("x-prism-cache"))
				.andExpect(header().doesNotExist("x-prism-fallback"))
				.andExpect(header().doesNotExist("x-prism-cost-usd"));
	}

	@TestConfiguration
	static class StubTransport {

		@Bean
		@Primary
		UpstreamTransport recordingTransport() {
			return new UpstreamTransport() {
				@Override
				public UpstreamResponse postJson(URI uri, String apiKey, JsonNode body) {
					return new UpstreamResponse(200, """
							{"id":"chatcmpl-test","object":"chat.completion"}
							""".getBytes(StandardCharsets.UTF_8));
				}
			};
		}

	}

}

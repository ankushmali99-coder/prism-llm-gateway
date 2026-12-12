package com.airtribe.prism.gateway;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest
@AutoConfigureMockMvc
@TestPropertySource(properties = "prism.gateway.max-request-bytes=80")
class RequestSizeTest {

	@Autowired
	private MockMvc mockMvc;

	@Test
	void oversizedBodyIsRejected() throws Exception {
		String body = "{\"model\":\"gpt-4o-mini\",\"messages\":[{\"role\":\"user\",\"content\":\"" + "x".repeat(120)
				+ "\"}]}";
		mockMvc.perform(post("/api/v1/chat/completions").contentType(MediaType.APPLICATION_JSON).content(body))
			.andExpect(status().isPayloadTooLarge())
			.andExpect(jsonPath("$.error.code").value("payload_too_large"));
	}

}

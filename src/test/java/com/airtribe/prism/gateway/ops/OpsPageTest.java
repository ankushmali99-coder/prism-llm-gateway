package com.airtribe.prism.gateway.ops;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest
@AutoConfigureMockMvc
class OpsPageTest {

	@Autowired
	private MockMvc mockMvc;

	@DynamicPropertySource
	static void avoidOnnx(DynamicPropertyRegistry registry) {
		registry.add("prism.embedder-dir", () -> "build/ops-no-onnx");
	}

	@Test
	void opsLoadsWithoutAdminToken() throws Exception {
		String body = mockMvc.perform(get("/ops")).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
		assertThat(body).contains("Usage by key", "Recent requests", "Cache hit rate");
		assertThat(body).doesNotContain("prism-admin-dev");
		assertThat(body).doesNotContain("mock-key-");
	}

}

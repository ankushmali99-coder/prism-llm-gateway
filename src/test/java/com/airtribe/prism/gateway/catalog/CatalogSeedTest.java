package com.airtribe.prism.gateway.catalog;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest
@AutoConfigureMockMvc
class CatalogSeedTest {

	@Autowired
	private JdbcTemplate jdbc;

	@Autowired
	private CatalogSeeder seeder;

	@Autowired
	private MockMvc mockMvc;

	@Test
	void healthChecksTheDatabase() throws Exception {
		mockMvc.perform(get("/health"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.status").value("ok"));
	}

	@Test
	void secondSeedKeepsFourRowsAndDoesNotResetUsage() {
		assertThat(jdbc.queryForObject("SELECT count(*) FROM model_prices", Integer.class)).isEqualTo(4);
		assertThat(jdbc.queryForObject("SELECT count(*) FROM virtual_keys", Integer.class)).isEqualTo(4);
		assertThat(jdbc.queryForList("SELECT virtual_key FROM virtual_keys ORDER BY virtual_key", String.class))
				.containsExactly(
						"prism-sk-budget-demo-0j1k2l",
						"prism-sk-free-7g8h9i",
						"prism-sk-research-4d5e6f",
						"prism-sk-search-1a2b3c");

		jdbc.update("""
				INSERT INTO usage_periods (
				    virtual_key, period, requests, prompt_tokens, completion_tokens, cost_usd, reserved_usd, cache_hits
				) VALUES ('prism-sk-search-1a2b3c', '2099-01', 3, 11, 7, 1.25, 0.50, 2)
				ON CONFLICT (virtual_key, period) DO UPDATE SET
				    requests = 3, prompt_tokens = 11, completion_tokens = 7,
				    cost_usd = 1.25, reserved_usd = 0.50, cache_hits = 2
				""");

		seeder.seed();

		assertThat(jdbc.queryForObject("SELECT count(*) FROM model_prices", Integer.class)).isEqualTo(4);
		assertThat(jdbc.queryForObject("SELECT count(*) FROM virtual_keys", Integer.class)).isEqualTo(4);
		assertThat(jdbc.queryForObject(
				"SELECT cost_usd FROM usage_periods WHERE virtual_key = 'prism-sk-search-1a2b3c' AND period = '2099-01'",
				BigDecimal.class)).isEqualByComparingTo("1.25");
		assertThat(jdbc.queryForObject(
				"SELECT requests FROM usage_periods WHERE virtual_key = 'prism-sk-search-1a2b3c' AND period = '2099-01'",
				Long.class)).isEqualTo(3L);
		assertThat(jdbc.queryForObject(
				"SELECT tokens_per_minute FROM virtual_keys WHERE virtual_key = 'prism-sk-search-1a2b3c'",
				Integer.class)).isEqualTo(100000);
	}

}

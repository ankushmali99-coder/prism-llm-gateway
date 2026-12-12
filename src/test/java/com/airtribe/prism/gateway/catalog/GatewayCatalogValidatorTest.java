package com.airtribe.prism.gateway.catalog;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;

import com.airtribe.prism.gateway.catalog.CatalogFiles.ModelPrice;

class GatewayCatalogValidatorTest {

	@Test
	void samplePackValidates() throws Exception {
		Map<String, ModelPrice> prices;
		try (var in = new ClassPathResource("data/model_pricing.json").getInputStream()) {
			prices = CatalogFiles.readPrices(in, "classpath:data/model_pricing.json");
		}
		GatewayConfig config;
		try (var in = new ClassPathResource("data/gateway_config.sample.json").getInputStream()) {
			config = CatalogFiles.readGatewayConfig(in, "classpath:data/gateway_config.sample.json");
		}
		GatewayCatalogValidator.validate(config, prices.keySet());
		assertThat(prices.get("alpha-small").inputPer1m()).isEqualByComparingTo("0.15");
		assertThat(prices.get("alpha-small").outputPer1m()).isEqualByComparingTo("0.60");
		assertThat(config.modelAliases().get("auto").routeByDifficulty())
				.containsEntry("simple", "fast")
				.containsEntry("complex", "smart");
	}

	@Test
	void seedKeysKeepExactValues() throws Exception {
		try (var in = new ClassPathResource("data/seed_keys.json").getInputStream()) {
			var tenants = CatalogFiles.readTenants(in, "classpath:data/seed_keys.json");
			assertThat(tenants).extracting(CatalogFiles.SeedTenant::virtualKey)
					.containsExactly(
							"prism-sk-search-1a2b3c",
							"prism-sk-research-4d5e6f",
							"prism-sk-free-7g8h9i",
							"prism-sk-budget-demo-0j1k2l");
			assertThat(tenants.get(0).tokensPerMinute()).isEqualTo(100000);
			assertThat(tenants.get(0).cacheSimilarityThreshold()).isEqualTo(0.92);
			assertThat(tenants.get(1).cacheEnabled()).isFalse();
			assertThat(tenants.get(1).cacheSimilarityThreshold()).isNull();
			assertThat(tenants.get(3).monthlyBudgetUsd()).isEqualByComparingTo("0.00001");
		}
	}

	@Test
	void unknownAliasTargetFailsFast() {
		String json = """
				{
				  "providers": [
				    {"name": "alpha", "base_url": "http://localhost:9001/v1", "api_key": "mock-key-alpha"}
				  ],
				  "model_aliases": {
				    "auto": {"route_by_difficulty": {"simple": "missing"}}
				  },
				  "retry": {"max_attempts": 3, "initial_backoff_ms": 200, "backoff_multiplier": 2},
				  "degradation": {"error_rate_threshold": 0.5, "window_seconds": 60, "p95_latency_ms": 5000}
				}
				""";
		GatewayConfig config = CatalogFiles.readGatewayConfig(
				new ByteArrayInputStream(json.getBytes(StandardCharsets.UTF_8)), "test-config");
		assertThatThrownBy(() -> GatewayCatalogValidator.validate(config, java.util.Set.of()))
				.isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("routes to unknown alias 'missing'");
	}

	@Test
	void unpricedChainModelFailsFast() {
		String json = """
				{
				  "providers": [
				    {"name": "alpha", "base_url": "http://localhost:9001/v1", "api_key": "mock-key-alpha"},
				    {"name": "beta", "base_url": "http://localhost:9002/v1", "api_key": "mock-key-beta"}
				  ],
				  "model_aliases": {
				    "fast": {"primary": "alpha-small", "fallbacks": ["beta-small"]}
				  },
				  "retry": {"max_attempts": 3, "initial_backoff_ms": 200, "backoff_multiplier": 2},
				  "degradation": {"error_rate_threshold": 0.5, "window_seconds": 60, "p95_latency_ms": 5000}
				}
				""";
		GatewayConfig config = CatalogFiles.readGatewayConfig(
				new ByteArrayInputStream(json.getBytes(StandardCharsets.UTF_8)), "test-config");
		assertThatThrownBy(() -> GatewayCatalogValidator.validate(config, java.util.Set.of("alpha-small")))
				.isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("unpriced model 'beta-small'");
	}

}

package com.airtribe.prism.gateway.catalog;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.PreparedStatement;
import java.sql.Types;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import com.airtribe.prism.gateway.catalog.CatalogFiles.ModelPrice;
import com.airtribe.prism.gateway.catalog.CatalogFiles.SeedTenant;
import com.airtribe.prism.gateway.config.PrismSettings;

@Component
public class CatalogSeeder implements ApplicationRunner {

	private static final Logger log = LoggerFactory.getLogger(CatalogSeeder.class);

	private final JdbcTemplate jdbc;

	private final PrismSettings settings;

	private volatile GatewayConfig gatewayConfig;

	public CatalogSeeder(JdbcTemplate jdbc, PrismSettings settings) {
		this.jdbc = jdbc;
		this.settings = settings;
	}

	public GatewayConfig gatewayConfig() {
		return gatewayConfig;
	}

	@Override
	public void run(ApplicationArguments args) {
		seed();
	}

	public void seed() {
		if (settings.getAdminKey().isBlank()) {
			throw new IllegalStateException("PRISM_ADMIN_KEY is blank");
		}
		Map<String, ModelPrice> prices = readPrices();
		List<SeedTenant> tenants = readTenants();
		GatewayConfig config = applyOverrides(readGatewayConfig());
		GatewayCatalogValidator.validate(config, prices.keySet());
		upsertPrices(prices);
		upsertTenants(tenants);
		this.gatewayConfig = config;
		log.info("Catalog ready: {} model prices, {} virtual keys, {} providers",
				prices.size(), tenants.size(), config.providers().size());
	}

	private Map<String, ModelPrice> readPrices() {
		ClassPathResource resource = new ClassPathResource("data/model_pricing.json");
		try (InputStream in = resource.getInputStream()) {
			return CatalogFiles.readPrices(in, "classpath:data/model_pricing.json");
		}
		catch (IOException ex) {
			throw new UncheckedIOException("Could not read classpath:data/model_pricing.json", ex);
		}
	}

	private List<SeedTenant> readTenants() {
		ClassPathResource resource = new ClassPathResource("data/seed_keys.json");
		try (InputStream in = resource.getInputStream()) {
			return CatalogFiles.readTenants(in, "classpath:data/seed_keys.json");
		}
		catch (IOException ex) {
			throw new UncheckedIOException("Could not read classpath:data/seed_keys.json", ex);
		}
	}

	private GatewayConfig readGatewayConfig() {
		String override = settings.getConfigPath().trim();
		if (!override.isEmpty()) {
			Path path = Path.of(override);
			if (!Files.isRegularFile(path)) {
				throw new IllegalStateException("PRISM_CONFIG_PATH does not point to a readable file");
			}
			try (InputStream in = Files.newInputStream(path)) {
				return CatalogFiles.readGatewayConfig(in, "PRISM_CONFIG_PATH");
			}
			catch (IOException ex) {
				throw new UncheckedIOException("Could not read PRISM_CONFIG_PATH", ex);
			}
		}
		ClassPathResource resource = new ClassPathResource("data/gateway_config.sample.json");
		try (InputStream in = resource.getInputStream()) {
			return CatalogFiles.readGatewayConfig(in, "classpath:data/gateway_config.sample.json");
		}
		catch (IOException ex) {
			throw new UncheckedIOException("Could not read classpath:data/gateway_config.sample.json", ex);
		}
	}

	private GatewayConfig applyOverrides(GatewayConfig config) {
		List<ProviderConfig> providers = new ArrayList<>();
		for (ProviderConfig provider : config.providers()) {
			String baseUrl = provider.baseUrl();
			String apiKey = provider.apiKey();
			PrismSettings.ProviderOverride override = overrideFor(provider.name());
			if (override != null) {
				if (!override.getBaseUrl().isBlank()) {
					baseUrl = override.getBaseUrl().trim();
				}
				if (!override.getApiKey().isBlank()) {
					apiKey = override.getApiKey();
				}
			}
			providers.add(new ProviderConfig(provider.name(), baseUrl, apiKey));
		}
		return new GatewayConfig(providers, config.modelAliases(), config.retry(), config.degradation());
	}

	private PrismSettings.ProviderOverride overrideFor(String name) {
		for (Map.Entry<String, PrismSettings.ProviderOverride> entry : settings.getProviderOverrides().entrySet()) {
			if (entry.getKey().equalsIgnoreCase(name)) {
				return entry.getValue();
			}
		}
		return null;
	}

	private void upsertPrices(Map<String, ModelPrice> prices) {
		jdbc.batchUpdate("""
				INSERT INTO model_prices (model, input_per_1m, output_per_1m)
				VALUES (?, ?, ?)
				ON CONFLICT (model) DO UPDATE SET
				    input_per_1m = EXCLUDED.input_per_1m,
				    output_per_1m = EXCLUDED.output_per_1m
				""", prices.values(), prices.size(), (PreparedStatement ps, ModelPrice price) -> {
			ps.setString(1, price.model());
			ps.setBigDecimal(2, price.inputPer1m());
			ps.setBigDecimal(3, price.outputPer1m());
		});
	}

	private void upsertTenants(List<SeedTenant> tenants) {
		for (SeedTenant tenant : tenants) {
			jdbc.update(connection -> {
				PreparedStatement ps = connection.prepareStatement("""
						INSERT INTO virtual_keys (
						    virtual_key, team, monthly_budget_usd, requests_per_minute, tokens_per_minute,
						    model_allowlist, cache_enabled, cache_similarity_threshold
						) VALUES (?, ?, ?, ?, ?, ?, ?, ?)
						ON CONFLICT (virtual_key) DO UPDATE SET
						    team = EXCLUDED.team,
						    monthly_budget_usd = EXCLUDED.monthly_budget_usd,
						    requests_per_minute = EXCLUDED.requests_per_minute,
						    tokens_per_minute = EXCLUDED.tokens_per_minute,
						    model_allowlist = EXCLUDED.model_allowlist,
						    cache_enabled = EXCLUDED.cache_enabled,
						    cache_similarity_threshold = EXCLUDED.cache_similarity_threshold
						""");
				ps.setString(1, tenant.virtualKey());
				ps.setString(2, tenant.team());
				ps.setBigDecimal(3, tenant.monthlyBudgetUsd());
				ps.setInt(4, tenant.requestsPerMinute());
				ps.setInt(5, tenant.tokensPerMinute());
				ps.setArray(6, connection.createArrayOf("text", tenant.modelAllowlist().toArray(String[]::new)));
				ps.setBoolean(7, tenant.cacheEnabled());
				if (tenant.cacheSimilarityThreshold() == null) {
					ps.setNull(8, Types.DOUBLE);
				}
				else {
					ps.setDouble(8, tenant.cacheSimilarityThreshold());
				}
				return ps;
			});
		}
	}

}

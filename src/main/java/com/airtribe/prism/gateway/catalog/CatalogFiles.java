package com.airtribe.prism.gateway.catalog;

import java.io.InputStream;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

public final class CatalogFiles {

	private static final JsonMapper MAPPER = JsonMapper.builder().build();

	private CatalogFiles() {
	}

	public record ModelPrice(String model, BigDecimal inputPer1m, BigDecimal outputPer1m) {
	}

	public record SeedTenant(
			String virtualKey,
			String team,
			BigDecimal monthlyBudgetUsd,
			int requestsPerMinute,
			int tokensPerMinute,
			List<String> modelAllowlist,
			boolean cacheEnabled,
			Double cacheSimilarityThreshold) {
	}

	public static Map<String, ModelPrice> readPrices(InputStream in, String source) {
		JsonNode root = readTree(in, source);
		if (!root.isObject()) {
			throw new IllegalStateException(source + " must be a JSON object");
		}
		Map<String, ModelPrice> prices = new LinkedHashMap<>();
		root.properties().forEach(entry -> {
			String model = entry.getKey();
			if (model.startsWith("_")) {
				return;
			}
			JsonNode price = entry.getValue();
			if (!price.isObject()) {
				throw new IllegalStateException(source + " price for '" + model + "' must be an object");
			}
			prices.put(model, new ModelPrice(
					model,
					money(price.get("input_per_1m"), source, model, "input_per_1m"),
					money(price.get("output_per_1m"), source, model, "output_per_1m")));
		});
		if (prices.isEmpty()) {
			throw new IllegalStateException(source + " does not contain any model prices");
		}
		return prices;
	}

	public static List<SeedTenant> readTenants(InputStream in, String source) {
		JsonNode root = readTree(in, source);
		JsonNode tenants = root.get("tenants");
		if (tenants == null || !tenants.isArray() || tenants.isEmpty()) {
			throw new IllegalStateException(source + " must contain a non-empty tenants array");
		}
		List<SeedTenant> seeds = new ArrayList<>();
		for (JsonNode tenant : tenants) {
			String team = text(tenant, "team", source);
			String virtualKey = text(tenant, "virtual_key", source);
			JsonNode rate = tenant.get("rate_limit");
			if (rate == null || !rate.isObject()) {
				throw new IllegalStateException(source + " tenant '" + team + "' is missing rate_limit");
			}
			if (rate.get("tokens_per_minute") == null || !rate.get("tokens_per_minute").isNumber()) {
				throw new IllegalStateException(source + " tenant '" + team + "' is missing rate_limit.tokens_per_minute");
			}
			JsonNode cache = tenant.get("semantic_cache");
			if (cache == null || !cache.isObject() || cache.get("enabled") == null || !cache.get("enabled").isBoolean()) {
				throw new IllegalStateException(source + " tenant '" + team + "' is missing semantic_cache.enabled");
			}
			boolean enabled = cache.get("enabled").asBoolean();
			Double threshold = null;
			JsonNode thresholdNode = cache.get("similarity_threshold");
			if (thresholdNode != null && !thresholdNode.isNull()) {
				if (!thresholdNode.isNumber()) {
					throw new IllegalStateException(source + " tenant '" + team + "' has a non-numeric similarity_threshold");
				}
				threshold = thresholdNode.asDouble();
			}
			if (enabled && (threshold == null || threshold <= 0 || threshold > 1)) {
				throw new IllegalStateException(source + " tenant '" + team + "' has invalid similarity_threshold");
			}
			seeds.add(new SeedTenant(
					virtualKey,
					team,
					money(tenant.get("monthly_budget_usd"), source, team, "monthly_budget_usd"),
					rate.get("requests_per_minute").asInt(),
					rate.get("tokens_per_minute").asInt(),
					stringList(tenant.get("model_allowlist"), source, team + " model_allowlist"),
					enabled,
					threshold));
		}
		return seeds;
	}

	public static GatewayConfig readGatewayConfig(InputStream in, String source) {
		JsonNode root = readTree(in, source);
		List<ProviderConfig> providers = new ArrayList<>();
		JsonNode providerNodes = root.get("providers");
		if (providerNodes == null || !providerNodes.isArray() || providerNodes.isEmpty()) {
			throw new IllegalStateException(source + " must contain a non-empty providers array");
		}
		for (JsonNode provider : providerNodes) {
			providers.add(new ProviderConfig(
					text(provider, "name", source),
					text(provider, "base_url", source),
					text(provider, "api_key", source)));
		}
		JsonNode aliases = root.get("model_aliases");
		if (aliases == null || !aliases.isObject() || aliases.isEmpty()) {
			throw new IllegalStateException(source + " must contain model_aliases");
		}
		Map<String, AliasConfig> modelAliases = new LinkedHashMap<>();
		aliases.properties().forEach(entry -> {
			JsonNode route = entry.getValue();
			Map<String, String> byDifficulty = null;
			JsonNode difficulty = route.get("route_by_difficulty");
			if (difficulty != null && !difficulty.isNull()) {
				if (!difficulty.isObject()) {
					throw new IllegalStateException(source + " alias '" + entry.getKey() + "' route_by_difficulty must be an object");
				}
				byDifficulty = new LinkedHashMap<>();
				for (Map.Entry<String, JsonNode> tier : difficulty.properties()) {
					if (tier.getKey().startsWith("_") || !tier.getValue().isString()) {
						continue;
					}
					byDifficulty.put(tier.getKey(), tier.getValue().asString());
				}
			}
			String primary = route.hasNonNull("primary") ? route.get("primary").asString() : null;
			List<String> fallbacks = route.has("fallbacks")
					? stringList(route.get("fallbacks"), source, entry.getKey() + " fallbacks")
					: List.of();
			modelAliases.put(entry.getKey(), new AliasConfig(primary, fallbacks, byDifficulty));
		});
		JsonNode retry = root.get("retry");
		if (retry == null || !retry.isObject()) {
			throw new IllegalStateException(source + " is missing retry");
		}
		JsonNode degradation = root.get("degradation");
		if (degradation == null || !degradation.isObject()) {
			throw new IllegalStateException(source + " is missing degradation");
		}
		return new GatewayConfig(
				List.copyOf(providers),
				Map.copyOf(modelAliases),
				new RetryConfig(
						retry.path("max_attempts").asInt(-1),
						retry.path("initial_backoff_ms").asInt(-1),
						retry.path("backoff_multiplier").asDouble(-1)),
				new DegradationConfig(
						degradation.path("error_rate_threshold").asDouble(-1),
						degradation.path("window_seconds").asInt(-1),
						degradation.path("p95_latency_ms").asInt(-1)));
	}

	private static JsonNode readTree(InputStream in, String source) {
		try {
			return MAPPER.readTree(in);
		}
		catch (RuntimeException ex) {
			throw new IllegalStateException(source + " is not valid JSON: " + ex.getMessage(), ex);
		}
	}

	private static String text(JsonNode node, String field, String source) {
		JsonNode value = node.get(field);
		if (value == null || !value.isString() || value.asString().isBlank()) {
			throw new IllegalStateException(source + " is missing " + field);
		}
		return value.asString();
	}

	private static BigDecimal money(JsonNode node, String source, String owner, String field) {
		if (node == null || !node.isNumber()) {
			throw new IllegalStateException(source + " '" + owner + "' is missing numeric " + field);
		}
		BigDecimal value = new BigDecimal(node.toString());
		if (value.signum() < 0) {
			throw new IllegalStateException(source + " '" + owner + "' has a negative " + field);
		}
		return value;
	}

	private static List<String> stringList(JsonNode node, String source, String label) {
		if (node == null || !node.isArray()) {
			throw new IllegalStateException(source + " " + label + " must be an array");
		}
		List<String> values = new ArrayList<>();
		for (JsonNode item : node) {
			if (!item.isString() || item.asString().isBlank()) {
				throw new IllegalStateException(source + " " + label + " must contain only non-blank strings");
			}
			values.add(item.asString());
		}
		return List.copyOf(values);
	}

}

package com.airtribe.prism.gateway.catalog;

import java.net.URI;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

public final class GatewayCatalogValidator {

	private GatewayCatalogValidator() {
	}

	public static void validate(GatewayConfig config, Set<String> pricedModels) {
		List<String> problems = new ArrayList<>();
		Set<String> providerNames = new LinkedHashSet<>();
		if (config.providers() == null || config.providers().isEmpty()) {
			problems.add("no providers are registered");
		}
		else {
			for (ProviderConfig provider : config.providers()) {
				if (provider.name() == null || provider.name().isBlank()) {
					problems.add("a provider is missing its name");
					continue;
				}
				if (!providerNames.add(provider.name())) {
					problems.add("duplicate provider name '" + provider.name() + "'");
				}
				if (!absoluteHttp(provider.baseUrl())) {
					problems.add("provider '" + provider.name() + "' base_url must be an absolute http or https URL");
				}
				if (provider.apiKey() == null || provider.apiKey().isBlank()) {
					problems.add("provider '" + provider.name() + "' is missing api_key");
				}
			}
		}
		Map<String, AliasConfig> aliases = config.modelAliases() == null ? Map.of() : config.modelAliases();
		if (aliases.isEmpty()) {
			problems.add("no model aliases are configured");
		}
		for (Map.Entry<String, AliasConfig> entry : aliases.entrySet()) {
			String alias = entry.getKey();
			AliasConfig route = entry.getValue();
			if (route.routesByDifficulty()) {
				if (route.primary() != null && !route.primary().isBlank()) {
					problems.add("alias '" + alias + "' cannot both route by difficulty and declare a primary model");
				}
				for (Map.Entry<String, String> tier : route.routeByDifficulty().entrySet()) {
					AliasConfig target = aliases.get(tier.getValue());
					if (target == null || target.primary() == null || target.primary().isBlank()) {
						problems.add("alias '" + alias + "' tier '" + tier.getKey()
								+ "' routes to unknown alias '" + tier.getValue() + "'");
					}
				}
				continue;
			}
			if (route.primary() == null || route.primary().isBlank()) {
				problems.add("alias '" + alias + "' has no primary model");
				continue;
			}
			List<String> chain = new ArrayList<>();
			chain.add(route.primary());
			if (route.fallbacks() != null) {
				chain.addAll(route.fallbacks());
			}
			for (String model : chain) {
				if (!pricedModels.contains(model)) {
					problems.add("alias '" + alias + "' references unpriced model '" + model + "'");
				}
				String provider = providerOf(model);
				if (!providerNames.contains(provider)) {
					problems.add("alias '" + alias + "' model '" + model + "' has no registered provider '" + provider + "'");
				}
			}
		}
		RetryConfig retry = config.retry();
		if (retry == null || retry.maxAttempts() < 1 || retry.initialBackoffMs() < 0 || retry.backoffMultiplier() < 1) {
			problems.add("retry must set max_attempts >= 1, initial_backoff_ms >= 0, and backoff_multiplier >= 1");
		}
		DegradationConfig degradation = config.degradation();
		if (degradation == null || degradation.errorRateThreshold() < 0 || degradation.errorRateThreshold() > 1
				|| degradation.windowSeconds() < 1 || degradation.p95LatencyMs() < 1) {
			problems.add("degradation must set error_rate_threshold in [0,1], window_seconds >= 1, and p95_latency_ms >= 1");
		}
		if (!problems.isEmpty()) {
			throw new IllegalStateException("Gateway config is invalid:\n- " + String.join("\n- ", problems));
		}
	}

	static String providerOf(String model) {
		int dash = model.lastIndexOf('-');
		return dash < 0 ? model : model.substring(0, dash).toLowerCase(Locale.ROOT);
	}

	private static boolean absoluteHttp(String baseUrl) {
		if (baseUrl == null || baseUrl.isBlank()) {
			return false;
		}
		try {
			URI uri = URI.create(baseUrl);
			String scheme = uri.getScheme();
			return uri.getHost() != null && ("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme));
		}
		catch (IllegalArgumentException ex) {
			return false;
		}
	}

}

package com.airtribe.prism.gateway.provider;

import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Supplier;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import com.airtribe.prism.gateway.catalog.CatalogSeeder;
import com.airtribe.prism.gateway.catalog.GatewayConfig;
import com.airtribe.prism.gateway.catalog.ProviderConfig;
import com.airtribe.prism.gateway.config.GatewayProperties;
import com.airtribe.prism.gateway.error.ModelNotFound;

@Component
public class ProviderRegistry {

	private final Supplier<GatewayConfig> config;

	private final Duration connectTimeout;

	private final Duration totalTimeout;

	private volatile Map<String, Provider> providers = Map.of();

	@Autowired
	public ProviderRegistry(CatalogSeeder seeder, GatewayProperties properties, List<Provider> installed) {
		this(seeder::gatewayConfig, properties.getConnectTimeout(), properties.getRequestTimeout());
		if (installed == null || installed.isEmpty()) {
			return;
		}
		Map<String, Provider> built = new HashMap<>();
		for (Provider provider : installed) {
			if (provider != null && provider.name() != null && !provider.name().isBlank()) {
				built.put(provider.name().toLowerCase(Locale.ROOT), provider);
			}
		}
		if (!built.isEmpty()) {
			providers = Map.copyOf(built);
		}
	}

	ProviderRegistry(Supplier<GatewayConfig> config, Duration connectTimeout, Duration totalTimeout) {
		this.config = config;
		this.connectTimeout = connectTimeout;
		this.totalTimeout = totalTimeout;
	}

	public Provider require(String model) {
		Provider provider = providers().get(providerName(model));
		if (provider == null) {
			throw new ModelNotFound(model);
		}
		return provider;
	}

	public boolean known(String model) {
		return providers().containsKey(providerName(model));
	}

	public static String providerName(String model) {
		int dash = model.lastIndexOf('-');
		String name = dash < 0 ? model : model.substring(0, dash);
		return name.toLowerCase(Locale.ROOT);
	}

	private Map<String, Provider> providers() {
		Map<String, Provider> current = providers;
		if (!current.isEmpty()) {
			return current;
		}
		synchronized (this) {
			if (!providers.isEmpty()) {
				return providers;
			}
			GatewayConfig loaded = config.get();
			if (loaded == null) {
				throw new IllegalStateException("Gateway config is not loaded");
			}
			Map<String, Provider> built = new HashMap<>();
			for (ProviderConfig provider : loaded.providers()) {
				built.put(provider.name().toLowerCase(Locale.ROOT), new OpenAiCompatProvider(
						provider.name(), provider.baseUrl(), provider.apiKey(), connectTimeout, totalTimeout));
			}
			providers = Map.copyOf(built);
			return providers;
		}
	}

}

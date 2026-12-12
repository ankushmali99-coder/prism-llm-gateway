package com.airtribe.prism.gateway.config;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "prism.gateway")
public class GatewayProperties {

	private String defaultProvider = "openai";

	private Duration requestTimeout = Duration.ofSeconds(60);

	private Duration connectTimeout = Duration.ofSeconds(10);

	private int maxRequestBytes = 1_048_576;

	private int shortPromptLimit = 100;

	private Map<String, Provider> providers = new LinkedHashMap<>();

	private Map<String, ModelRoute> models = new LinkedHashMap<>();

	private Map<String, TokenPrice> pricing = new LinkedHashMap<>();

	public String getDefaultProvider() {
		return defaultProvider == null || defaultProvider.isBlank() ? "openai" : defaultProvider;
	}

	public void setDefaultProvider(String defaultProvider) {
		this.defaultProvider = defaultProvider;
	}

	public Duration getRequestTimeout() {
		return requestTimeout == null ? Duration.ofSeconds(60) : requestTimeout;
	}

	public void setRequestTimeout(Duration requestTimeout) {
		this.requestTimeout = requestTimeout;
	}

	public Duration getConnectTimeout() {
		return connectTimeout == null ? Duration.ofSeconds(10) : connectTimeout;
	}

	public void setConnectTimeout(Duration connectTimeout) {
		this.connectTimeout = connectTimeout;
	}

	public int getMaxRequestBytes() {
		return maxRequestBytes > 0 ? maxRequestBytes : 1_048_576;
	}

	public void setMaxRequestBytes(int maxRequestBytes) {
		this.maxRequestBytes = maxRequestBytes;
	}

	public int getShortPromptLimit() {
		return shortPromptLimit > 0 ? shortPromptLimit : 100;
	}

	public void setShortPromptLimit(int shortPromptLimit) {
		this.shortPromptLimit = shortPromptLimit;
	}

	public Map<String, Provider> getProviders() {
		return providers;
	}

	public void setProviders(Map<String, Provider> providers) {
		this.providers = providers == null ? new LinkedHashMap<>() : providers;
	}

	public Map<String, ModelRoute> getModels() {
		return models == null ? new LinkedHashMap<>() : models;
	}

	public void setModels(Map<String, ModelRoute> models) {
		this.models = models == null ? new LinkedHashMap<>() : models;
	}

	public Map<String, TokenPrice> getPricing() {
		return pricing == null ? new LinkedHashMap<>() : pricing;
	}

	public void setPricing(Map<String, TokenPrice> pricing) {
		this.pricing = pricing == null ? new LinkedHashMap<>() : pricing;
	}

	public static class Provider {

		private String baseUrl;

		private String apiKey = "";

		private String chatPath = "/v1/chat/completions";

		private boolean apiKeyRequired = true;

		private String model = "";

		public String getBaseUrl() {
			return baseUrl;
		}

		public void setBaseUrl(String baseUrl) {
			this.baseUrl = baseUrl;
		}

		public String getApiKey() {
			return apiKey == null ? "" : apiKey;
		}

		public void setApiKey(String apiKey) {
			this.apiKey = apiKey;
		}

		public String getChatPath() {
			return chatPath == null || chatPath.isBlank() ? "/v1/chat/completions" : chatPath;
		}

		public void setChatPath(String chatPath) {
			this.chatPath = chatPath;
		}

		public boolean isApiKeyRequired() {
			return apiKeyRequired;
		}

		public void setApiKeyRequired(boolean apiKeyRequired) {
			this.apiKeyRequired = apiKeyRequired;
		}

		public boolean isConfigured() {
			return !apiKeyRequired || !getApiKey().isBlank();
		}

		public String getModel() {
			return model == null ? "" : model;
		}

		public void setModel(String model) {
			this.model = model;
		}

		@Override
		public String toString() {
			return "Provider[baseUrl=" + baseUrl + ", chatPath=" + chatPath + ", apiKeyRequired=" + apiKeyRequired
					+ ", apiKey=" + (getApiKey().isBlank() ? "absent" : "present") + "]";
		}

	}

	public static class ModelRoute {

		private String provider = "";

		private String model = "";

		private List<ModelTarget> fallbacks = new ArrayList<>();

		public String getProvider() {
			return provider == null ? "" : provider;
		}

		public void setProvider(String provider) {
			this.provider = provider;
		}

		public String getModel() {
			return model == null ? "" : model;
		}

		public void setModel(String model) {
			this.model = model;
		}

		public List<ModelTarget> getFallbacks() {
			return fallbacks == null ? List.of() : fallbacks;
		}

		public void setFallbacks(List<ModelTarget> fallbacks) {
			this.fallbacks = fallbacks == null ? new ArrayList<>() : fallbacks;
		}

	}

	public static class ModelTarget {

		private String provider = "";

		private String model = "";

		public String getProvider() {
			return provider == null ? "" : provider;
		}

		public void setProvider(String provider) {
			this.provider = provider;
		}

		public String getModel() {
			return model == null ? "" : model;
		}

		public void setModel(String model) {
			this.model = model;
		}

	}

	public static class TokenPrice {

		private String inputPer1m = "0";

		private String outputPer1m = "0";

		public String getInputPer1m() {
			return inputPer1m;
		}

		public void setInputPer1m(String inputPer1m) {
			this.inputPer1m = inputPer1m;
		}

		public String getOutputPer1m() {
			return outputPer1m;
		}

		public void setOutputPer1m(String outputPer1m) {
			this.outputPer1m = outputPer1m;
		}

		public BigDecimal inputPerMillion() {
			return decimal(inputPer1m);
		}

		public BigDecimal outputPerMillion() {
			return decimal(outputPer1m);
		}

		private static BigDecimal decimal(String raw) {
			if (raw == null || raw.isBlank()) {
				return BigDecimal.ZERO;
			}
			return new BigDecimal(raw.trim());
		}

	}

}

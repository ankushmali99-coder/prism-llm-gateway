package com.airtribe.prism.gateway.config;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "prism")
public class PrismSettings {

	private String adminKey = "prism-admin-dev";

	private String configPath = "";

	private int defaultCompletionTokens = 64;

	private boolean retryJitter = true;

	private Duration cacheTtl = Duration.ofHours(24);

	private int cacheMaxCandidates = 32;

	private double cacheTemperatureLimit = 0.2;

	private String embedderDir = "models/minilm";

	private Map<String, ProviderOverride> providerOverrides = new LinkedHashMap<>();

	public String getAdminKey() {
		return adminKey == null ? "" : adminKey;
	}

	public void setAdminKey(String adminKey) {
		this.adminKey = adminKey;
	}

	public String getConfigPath() {
		return configPath == null ? "" : configPath;
	}

	public void setConfigPath(String configPath) {
		this.configPath = configPath;
	}

	public int getDefaultCompletionTokens() {
		return defaultCompletionTokens > 0 ? defaultCompletionTokens : 64;
	}

	public void setDefaultCompletionTokens(int defaultCompletionTokens) {
		this.defaultCompletionTokens = defaultCompletionTokens;
	}

	public boolean isRetryJitter() {
		return retryJitter;
	}

	public void setRetryJitter(boolean retryJitter) {
		this.retryJitter = retryJitter;
	}

	public Duration getCacheTtl() {
		return cacheTtl == null || cacheTtl.isNegative() || cacheTtl.isZero() ? Duration.ofHours(24) : cacheTtl;
	}

	public void setCacheTtl(Duration cacheTtl) {
		this.cacheTtl = cacheTtl;
	}

	public int getCacheMaxCandidates() {
		return cacheMaxCandidates > 0 ? cacheMaxCandidates : 32;
	}

	public void setCacheMaxCandidates(int cacheMaxCandidates) {
		this.cacheMaxCandidates = cacheMaxCandidates;
	}

	public double getCacheTemperatureLimit() {
		return cacheTemperatureLimit;
	}

	public void setCacheTemperatureLimit(double cacheTemperatureLimit) {
		this.cacheTemperatureLimit = cacheTemperatureLimit;
	}

	public String getEmbedderDir() {
		return embedderDir == null || embedderDir.isBlank() ? "models/minilm" : embedderDir;
	}

	public void setEmbedderDir(String embedderDir) {
		this.embedderDir = embedderDir;
	}

	public Map<String, ProviderOverride> getProviderOverrides() {
		return providerOverrides;
	}

	public void setProviderOverrides(Map<String, ProviderOverride> providerOverrides) {
		this.providerOverrides = providerOverrides == null ? new LinkedHashMap<>() : providerOverrides;
	}

	public static class ProviderOverride {

		private String baseUrl = "";

		private String apiKey = "";

		public String getBaseUrl() {
			return baseUrl == null ? "" : baseUrl;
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

	}

}

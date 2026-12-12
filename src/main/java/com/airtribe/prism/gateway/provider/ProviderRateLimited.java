package com.airtribe.prism.gateway.provider;

public final class ProviderRateLimited extends ProviderCallException {

	private final Integer retryAfterSeconds;

	public ProviderRateLimited(String providerName, Integer retryAfterSeconds) {
		super(providerName, "Provider '" + providerName + "' rate limited the request");
		this.retryAfterSeconds = retryAfterSeconds;
	}

	public Integer retryAfterSeconds() {
		return retryAfterSeconds;
	}

}

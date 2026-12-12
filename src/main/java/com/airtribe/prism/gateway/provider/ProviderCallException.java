package com.airtribe.prism.gateway.provider;

public sealed class ProviderCallException extends RuntimeException
		permits ProviderTimeout, ProviderRateLimited, ProviderUnavailable, ProviderBadRequest {

	private final String providerName;

	protected ProviderCallException(String providerName, String message) {
		super(message);
		this.providerName = providerName;
	}

	public String providerName() {
		return providerName;
	}

}

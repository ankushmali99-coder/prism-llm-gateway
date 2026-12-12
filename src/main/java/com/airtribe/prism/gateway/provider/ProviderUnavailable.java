package com.airtribe.prism.gateway.provider;

public final class ProviderUnavailable extends ProviderCallException {

	public ProviderUnavailable(String providerName, String message) {
		super(providerName, message);
	}

}

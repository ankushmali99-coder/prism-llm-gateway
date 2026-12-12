package com.airtribe.prism.gateway.provider;

public final class ProviderTimeout extends ProviderCallException {

	public ProviderTimeout(String providerName, String message) {
		super(providerName, message);
	}

}

package com.airtribe.prism.gateway.provider;

public final class ProviderBadRequest extends ProviderCallException {

	private final int status;

	public ProviderBadRequest(String providerName, int status) {
		super(providerName, "Provider '" + providerName + "' rejected the request (" + status + ")");
		this.status = status;
	}

	public int status() {
		return status;
	}

}

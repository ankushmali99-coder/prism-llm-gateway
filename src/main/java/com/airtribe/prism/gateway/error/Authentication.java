package com.airtribe.prism.gateway.error;

public final class Authentication extends PrismException {

	public Authentication() {
		super("Invalid API key.");
	}

	@Override
	public int status() {
		return 401;
	}

	@Override
	public String type() {
		return "authentication_error";
	}

	@Override
	public String code() {
		return "authentication_error";
	}

}

package com.airtribe.prism.gateway.error;

public final class Upstream extends PrismException {

	public Upstream(String message) {
		super(message);
	}

	@Override
	public int status() {
		return 502;
	}

	@Override
	public String type() {
		return "upstream_error";
	}

	@Override
	public String code() {
		return "upstream_error";
	}

}

package com.airtribe.prism.gateway.error;

public final class InvalidRequest extends PrismException {

	public InvalidRequest(String message) {
		super(message);
	}

	@Override
	public int status() {
		return 400;
	}

	@Override
	public String type() {
		return "invalid_request_error";
	}

	@Override
	public String code() {
		return "invalid_request_error";
	}

}

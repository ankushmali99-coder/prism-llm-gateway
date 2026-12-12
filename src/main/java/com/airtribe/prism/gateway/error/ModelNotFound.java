package com.airtribe.prism.gateway.error;

public final class ModelNotFound extends PrismException {

	public ModelNotFound(String model) {
		super("Unknown model '" + model + "'.");
	}

	@Override
	public int status() {
		return 404;
	}

	@Override
	public String type() {
		return "not_found_error";
	}

	@Override
	public String code() {
		return "not_found_error";
	}

}

package com.airtribe.prism.gateway.error;

import java.util.List;

public final class ModelNotAllowed extends PrismException {

	public ModelNotAllowed(String requested, List<String> allowed) {
		super("Model '" + requested + "' is not enabled for this key. Allowed models: " + String.join(", ", allowed));
	}

	@Override
	public int status() {
		return 403;
	}

	@Override
	public String type() {
		return "model_not_allowed";
	}

	@Override
	public String code() {
		return "model_not_allowed";
	}

}

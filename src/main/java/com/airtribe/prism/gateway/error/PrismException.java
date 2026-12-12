package com.airtribe.prism.gateway.error;

public abstract sealed class PrismException extends RuntimeException
		permits Authentication, ModelNotAllowed, RateLimit, BudgetExceeded, ModelNotFound, InvalidRequest, Upstream {

	protected PrismException(String message) {
		super(message);
	}

	public abstract int status();

	public abstract String type();

	public abstract String code();

}

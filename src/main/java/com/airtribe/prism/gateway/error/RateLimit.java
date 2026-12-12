package com.airtribe.prism.gateway.error;

public final class RateLimit extends PrismException {

	private final int retryAfterSeconds;

	public RateLimit(int limit, int retryAfterSeconds) {
		super("Rate limit of " + limit + " requests per minute exceeded.");
		this.retryAfterSeconds = Math.max(1, retryAfterSeconds);
	}

	public int retryAfterSeconds() {
		return retryAfterSeconds;
	}

	@Override
	public int status() {
		return 429;
	}

	@Override
	public String type() {
		return "rate_limit_exceeded";
	}

	@Override
	public String code() {
		return "rate_limit_exceeded";
	}

}

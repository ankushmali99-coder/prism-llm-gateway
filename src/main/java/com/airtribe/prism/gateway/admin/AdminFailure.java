package com.airtribe.prism.gateway.admin;

public final class AdminFailure extends RuntimeException {

	private final int status;

	private final String type;

	private final String code;

	private AdminFailure(int status, String type, String message) {
		super(message);
		this.status = status;
		this.type = type;
		this.code = type;
	}

	public static AdminFailure invalid(String message) {
		return new AdminFailure(400, "invalid_request_error", message);
	}

	public static AdminFailure notFound() {
		return new AdminFailure(404, "not_found_error", "Unknown API key.");
	}

	public int status() {
		return status;
	}

	public String type() {
		return type;
	}

	public String code() {
		return code;
	}

}

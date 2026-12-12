package com.airtribe.prism.gateway.admin;

import java.util.LinkedHashMap;
import java.util.Map;

public final class AdminErrors {

	private AdminErrors() {
	}

	public static Map<String, Object> body(String message, String type, String code) {
		Map<String, String> error = new LinkedHashMap<>();
		error.put("message", message);
		error.put("type", type);
		error.put("code", code);
		Map<String, Object> body = new LinkedHashMap<>();
		body.put("error", error);
		return body;
	}

}

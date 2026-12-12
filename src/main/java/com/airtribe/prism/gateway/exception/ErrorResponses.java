package com.airtribe.prism.gateway.exception;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Map;

import org.springframework.http.MediaType;

import jakarta.servlet.http.HttpServletResponse;

public final class ErrorResponses {

	private ErrorResponses() {
	}

	public static Map<String, Object> body(String code, String message) {
		return Map.of("error", Map.of("code", code, "message", message));
	}

	public static void write(HttpServletResponse response, int status, String code, String message) throws IOException {
		response.setStatus(status);
		response.setCharacterEncoding(StandardCharsets.UTF_8.name());
		response.setContentType(MediaType.APPLICATION_JSON_VALUE);
		response.getWriter().write("{\"error\":{\"code\":\"" + code + "\",\"message\":\"" + message + "\"}}");
	}

}

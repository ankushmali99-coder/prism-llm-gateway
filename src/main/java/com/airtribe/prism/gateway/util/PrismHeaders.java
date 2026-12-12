package com.airtribe.prism.gateway.util;

import org.springframework.http.HttpHeaders;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

public final class PrismHeaders {

	public static final String PROVIDER = "x-prism-provider";

	public static final String CACHE = "x-prism-cache";

	public static final String FALLBACK = "x-prism-fallback";

	public static final String COST_USD = "x-prism-cost-usd";

	public static final String COST_ESTIMATED = "x-prism-cost-estimated";

	public static final String ROUTED_TO = "x-prism-routed-to";

	private static final String CHAT_PATH = "/v1/chat/completions";

	private PrismHeaders() {
	}

	public static boolean isUnifiedChat(HttpServletRequest request) {
		return CHAT_PATH.equals(request.getRequestURI()) || CHAT_PATH.equals(request.getServletPath());
	}

	public static void apply(HttpHeaders headers, String provider, String cache, boolean fallback, String cost) {
		headers.set(PROVIDER, token(provider, "none"));
		headers.set(CACHE, "hit".equals(cache) ? "hit" : "miss");
		headers.set(FALLBACK, fallback ? "true" : "false");
		headers.set(COST_USD, token(cost, "0.00000000"));
	}

	public static void writeDefault(HttpServletResponse response) {
		response.setHeader(PROVIDER, "none");
		response.setHeader(CACHE, "miss");
		response.setHeader(FALLBACK, "false");
		response.setHeader(COST_USD, "0.00000000");
	}

	private static String token(String value, String fallback) {
		if (value == null) {
			return fallback;
		}
		String cleaned = value.replace("\r", "").replace("\n", "").trim();
		return cleaned.isEmpty() ? fallback : cleaned;
	}

}

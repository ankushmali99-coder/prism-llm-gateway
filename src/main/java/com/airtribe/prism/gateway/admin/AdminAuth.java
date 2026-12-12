package com.airtribe.prism.gateway.admin;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

import com.airtribe.prism.gateway.limits.LimitsService;

public final class AdminAuth {

	private AdminAuth() {
	}

	public static boolean allowed(String configuredKey, String authorization) {
		if (configuredKey == null || configuredKey.isBlank()) {
			return false;
		}
		String token = LimitsService.bearerToken(authorization);
		if (token == null) {
			return false;
		}
		byte[] expected = configuredKey.getBytes(StandardCharsets.UTF_8);
		byte[] presented = token.getBytes(StandardCharsets.UTF_8);
		return MessageDigest.isEqual(expected, presented);
	}

}

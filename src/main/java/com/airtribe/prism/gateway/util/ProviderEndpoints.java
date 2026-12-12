package com.airtribe.prism.gateway.util;

import java.net.URI;

import com.airtribe.prism.gateway.config.GatewayProperties.Provider;
import com.airtribe.prism.gateway.exception.GatewayException;

public final class ProviderEndpoints {

	private ProviderEndpoints() {
	}

	public static URI chat(Provider provider) {
		String baseUrl = provider.getBaseUrl() == null ? "" : provider.getBaseUrl().trim();
		URI base;
		try {
			base = URI.create(baseUrl);
		}
		catch (IllegalArgumentException exception) {
			throw new GatewayException(500, "provider_misconfigured", "Provider base URL is invalid");
		}
		String scheme = base.getScheme();
		if (base.getHost() == null || scheme == null || !(scheme.equals("http") || scheme.equals("https"))) {
			throw new GatewayException(500, "provider_misconfigured",
					"Provider base URL must be an absolute http or https URL");
		}
		String path = provider.getChatPath().trim();
		if (!path.startsWith("/")) {
			path = "/" + path;
		}
		if (path.contains("://") || path.contains("..")) {
			throw new GatewayException(500, "provider_misconfigured", "Provider chat path is invalid");
		}
		return URI.create(scheme + "://" + base.getRawAuthority() + path);
	}

}

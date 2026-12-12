package com.airtribe.prism.gateway.catalog;

import java.util.List;
import java.util.Map;

public record GatewayConfig(
		List<ProviderConfig> providers,
		Map<String, AliasConfig> modelAliases,
		RetryConfig retry,
		DegradationConfig degradation) {
}

package com.airtribe.prism.gateway.catalog;

import java.util.List;
import java.util.Map;

public record AliasConfig(String primary, List<String> fallbacks, Map<String, String> routeByDifficulty) {

	public boolean routesByDifficulty() {
		return routeByDifficulty != null && !routeByDifficulty.isEmpty();
	}

}

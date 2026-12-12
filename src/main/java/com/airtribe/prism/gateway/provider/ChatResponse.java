package com.airtribe.prism.gateway.provider;

import tools.jackson.databind.JsonNode;

public record ChatResponse(JsonNode body, Usage usage) {

	public record Usage(long promptTokens, long completionTokens) {
	}

}

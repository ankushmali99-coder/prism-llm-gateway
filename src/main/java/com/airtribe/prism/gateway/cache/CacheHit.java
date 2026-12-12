package com.airtribe.prism.gateway.cache;

import tools.jackson.databind.JsonNode;

public record CacheHit(JsonNode body, long promptTokens, long completionTokens, double similarity) {
}

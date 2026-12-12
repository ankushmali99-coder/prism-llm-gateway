package com.airtribe.prism.gateway.provider;

import tools.jackson.databind.JsonNode;

public record ChatRequest(String model, JsonNode body) {
}

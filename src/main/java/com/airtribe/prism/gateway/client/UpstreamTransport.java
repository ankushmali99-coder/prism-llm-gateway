package com.airtribe.prism.gateway.client;

import java.net.URI;

import com.airtribe.prism.gateway.dto.UpstreamResponse;

import tools.jackson.databind.JsonNode;

public interface UpstreamTransport {

	UpstreamResponse postJson(URI uri, String apiKey, JsonNode body);

}

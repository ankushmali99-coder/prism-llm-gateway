package com.airtribe.prism.gateway.service;

import java.net.URI;
import java.util.Set;
import java.util.regex.Pattern;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;

import com.airtribe.prism.gateway.client.UpstreamTransport;
import com.airtribe.prism.gateway.config.GatewayProperties;
import com.airtribe.prism.gateway.config.GatewayProperties.Provider;
import com.airtribe.prism.gateway.dto.UpstreamResponse;
import com.airtribe.prism.gateway.exception.GatewayException;
import com.airtribe.prism.gateway.util.ProviderEndpoints;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

@Service
public class GatewayService {

	private static final Logger log = LoggerFactory.getLogger(GatewayService.class);

	private static final Pattern PROVIDER_ID = Pattern.compile("[A-Za-z0-9_-]{1,64}");

	private static final Set<String> ROLES = Set.of("system", "user", "assistant", "tool");

	private static final int MAX_MESSAGES = 100;

	private static final int MAX_CONTENT_CHARS = 100_000;

	private final GatewayProperties properties;

	private final UpstreamTransport upstream;

	private final JsonMapper mapper = JsonMapper.builder().build();

	public GatewayService(GatewayProperties properties, UpstreamTransport upstream) {
		this.properties = properties;
		this.upstream = upstream;
	}

	public void validateConfiguration() {
		if (!PROVIDER_ID.matcher(properties.getDefaultProvider()).matches()) {
			throw new IllegalStateException("prism.gateway.default-provider is invalid");
		}
		if (!properties.getProviders().containsKey(properties.getDefaultProvider())) {
			throw new IllegalStateException("prism.gateway.default-provider is not listed under providers");
		}
		properties.getProviders().forEach((id, provider) -> {
			if (!PROVIDER_ID.matcher(id).matches()) {
				throw new IllegalStateException("A provider id is invalid");
			}
			chatUri(provider);
		});
	}

	public JsonNode status() {
		ObjectNode root = mapper.createObjectNode();
		root.put("name", "prism-llm-gateway");
		root.put("defaultProvider", properties.getDefaultProvider());
		ArrayNode providers = root.putArray("providers");
		properties.getProviders().forEach((id, provider) -> {
			ObjectNode item = providers.addObject();
			item.put("id", id);
			item.put("baseUrl", provider.getBaseUrl());
			item.put("chatPath", provider.getChatPath());
			item.put("apiKeyRequired", provider.isApiKeyRequired());
			item.put("configured", provider.isConfigured());
		});
		return root;
	}

	public ResponseEntity<JsonNode> complete(JsonNode request) {
		if (request == null || !request.isObject()) {
			throw new GatewayException(400, "invalid_request", "Body must be a JSON object");
		}
		ObjectNode copy = (ObjectNode) request.deepCopy();
		String providerId = resolveProviderId(copy);
		Provider provider = properties.getProviders().get(providerId);
		if (provider == null) {
			throw new GatewayException(404, "unknown_provider", "Unknown provider '" + providerId + "'");
		}
		validateChat(copy);
		if (!provider.isConfigured()) {
			throw new GatewayException(503, "provider_not_configured",
					"Provider '" + providerId + "' has no API key. Set the matching environment variable and restart.");
		}
		URI uri = chatUri(provider);
		log.info("Forwarding chat completion to provider {} at host {}", providerId, uri.getHost());
		UpstreamResponse response = upstream.postJson(uri, provider.getApiKey(), copy);
		log.info("Upstream provider {} responded {}", providerId, response.status());
		return ResponseEntity.status(response.status())
			.contentType(MediaType.APPLICATION_JSON)
			.body(parseUpstream(response.body()));
	}

	private String resolveProviderId(ObjectNode body) {
		JsonNode providerNode = body.remove("provider");
		String providerId = properties.getDefaultProvider();
		if (providerNode != null && !providerNode.isNull()) {
			if (!providerNode.isTextual()) {
				throw new GatewayException(400, "invalid_request", "Field 'provider' must be a string");
			}
			providerId = providerNode.asText().trim();
		}
		if (!PROVIDER_ID.matcher(providerId).matches()) {
			throw new GatewayException(400, "invalid_request",
					"Provider id must be 1-64 characters of letters, digits, '_' or '-'");
		}
		return providerId;
	}

	private void validateChat(ObjectNode body) {
		JsonNode model = body.get("model");
		if (model == null || !model.isTextual() || model.asText().isBlank() || model.asText().length() > 128) {
			throw new GatewayException(400, "invalid_request",
					"Field 'model' must be a non-blank string up to 128 characters");
		}
		JsonNode messages = body.get("messages");
		if (messages == null || !messages.isArray() || messages.isEmpty()) {
			throw new GatewayException(400, "invalid_request", "Field 'messages' must be a non-empty array");
		}
		if (messages.size() > MAX_MESSAGES) {
			throw new GatewayException(400, "invalid_request", "Field 'messages' accepts at most 100 messages");
		}
		for (JsonNode message : messages) {
			if (message == null || !message.isObject()) {
				throw new GatewayException(400, "invalid_request", "Each message must be an object");
			}
			JsonNode role = message.get("role");
			if (role == null || !role.isTextual() || !ROLES.contains(role.asText())) {
				throw new GatewayException(400, "invalid_request",
						"Each message role must be system, user, assistant, or tool");
			}
			JsonNode content = message.get("content");
			if (content == null || !content.isTextual()) {
				throw new GatewayException(400, "invalid_request", "Each message content must be a string");
			}
			if (content.asText().length() > MAX_CONTENT_CHARS) {
				throw new GatewayException(400, "invalid_request", "Message content exceeds 100000 characters");
			}
		}
		if (body.has("temperature")) {
			JsonNode temperature = body.get("temperature");
			if (!temperature.isNumber()) {
				throw new GatewayException(400, "invalid_request", "Field 'temperature' must be a number");
			}
			double value = temperature.asDouble();
			if (value < 0 || value > 2) {
				throw new GatewayException(400, "invalid_request", "Field 'temperature' must be between 0 and 2");
			}
		}
		if (body.has("max_tokens")) {
			JsonNode maxTokens = body.get("max_tokens");
			if (!maxTokens.isIntegralNumber() || maxTokens.asInt() < 1 || maxTokens.asInt() > 32_000) {
				throw new GatewayException(400, "invalid_request", "Field 'max_tokens' must be an integer from 1 to 32000");
			}
		}
		JsonNode stream = body.get("stream");
		if (stream != null && !stream.isNull()) {
			if (!stream.isBoolean()) {
				throw new GatewayException(400, "invalid_request", "Field 'stream' must be a boolean");
			}
			if (stream.asBoolean()) {
				throw new GatewayException(400, "streaming_unsupported",
						"Streaming is not enabled. Send the request with stream set to false.");
			}
		}
	}

	private JsonNode parseUpstream(byte[] body) {
		if (body == null || body.length == 0) {
			throw new GatewayException(502, "upstream_invalid", "Upstream returned an empty body");
		}
		try {
			JsonNode parsed = mapper.readTree(body);
			if (parsed == null || parsed.isNull()) {
				throw new GatewayException(502, "upstream_invalid", "Upstream returned an empty body");
			}
			return parsed;
		}
		catch (JacksonException exception) {
			throw new GatewayException(502, "upstream_invalid", "Upstream returned a non-JSON body");
		}
	}

	private URI chatUri(Provider provider) {
		return ProviderEndpoints.chat(provider);
	}

}

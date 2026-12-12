package com.airtribe.prism.gateway.service;

import java.math.BigDecimal;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;

import com.airtribe.prism.gateway.cache.ExactCompletionCache;
import com.airtribe.prism.gateway.client.UpstreamTransport;
import com.airtribe.prism.gateway.config.GatewayProperties;
import com.airtribe.prism.gateway.config.GatewayProperties.ModelRoute;
import com.airtribe.prism.gateway.config.GatewayProperties.ModelTarget;
import com.airtribe.prism.gateway.config.GatewayProperties.Provider;
import com.airtribe.prism.gateway.config.GatewayProperties.TokenPrice;
import com.airtribe.prism.gateway.dto.UpstreamResponse;
import com.airtribe.prism.gateway.exception.GatewayException;
import com.airtribe.prism.gateway.util.PrismHeaders;
import com.airtribe.prism.gateway.util.ProviderEndpoints;
import com.airtribe.prism.gateway.util.RequestCost;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

@Service
public class UnifiedChatService {

	private static final Logger log = LoggerFactory.getLogger(UnifiedChatService.class);

	private static final Pattern ALIAS = Pattern.compile("[A-Za-z0-9_-]{1,64}");

	private static final Pattern MODEL_NAME = Pattern.compile("[A-Za-z0-9_.:-]{1,128}");

	private static final Set<String> ROLES = Set.of("system", "user", "assistant", "tool");

	private static final int MAX_MESSAGES = 100;

	private static final int MAX_CONTENT_CHARS = 100_000;

	private final GatewayProperties properties;

	private final UpstreamTransport upstream;

	private final ExactCompletionCache cache;

	private final JsonMapper mapper = JsonMapper.builder().build();

	public UnifiedChatService(GatewayProperties properties, UpstreamTransport upstream, ExactCompletionCache cache) {
		this.properties = properties;
		this.upstream = upstream;
		this.cache = cache;
	}

	public void validateConfiguration() {
		if (properties.getProviders().size() < 2) {
			throw new IllegalStateException("prism.gateway.providers must configure at least 2 providers");
		}
		properties.getProviders().forEach((id, provider) -> {
			if (!MODEL_NAME.matcher(provider.getModel()).matches() || provider.getModel().contains("..")) {
				throw new IllegalStateException("Provider '" + id + "' must set an upstream model");
			}
		});
		if (properties.getModels().isEmpty()) {
			throw new IllegalStateException("prism.gateway.models must configure at least one model alias");
		}
		properties.getPricing().forEach((model, price) -> {
			requirePrice(model, price.getInputPer1m());
			requirePrice(model, price.getOutputPer1m());
		});
		properties.getModels().forEach((alias, route) -> {
			if (!ALIAS.matcher(alias).matches()) {
				throw new IllegalStateException("Model alias '" + alias + "' is invalid");
			}
			requireTarget(alias, route.getProvider(), route.getModel());
			for (ModelTarget fallback : route.getFallbacks()) {
				requireTarget(alias, fallback.getProvider(), fallback.getModel());
			}
		});
	}

	public ResponseEntity<JsonNode> complete(JsonNode request) {
		ObjectNode copy;
		if (request != null && request.isTextual()) {
			copy = mapper.createObjectNode();
			copy.put("prompt", request.asText());
		}
		else if (request != null && request.isObject()) {
			copy = (ObjectNode) request.deepCopy();
		}
		else {
			return fail(400, "invalid_request_error", "invalid_request",
					"Body must be a prompt string or a JSON object with a prompt");
		}
		ResponseEntity<JsonNode> rejected = validate(copy);
		if (rejected != null) {
			return rejected;
		}
		String prompt = readPrompt(copy);
		if (prompt == null) {
			return invalid("Provide a prompt string, or messages that include a user prompt");
		}
		if (prompt.isBlank()) {
			return invalid("Prompt must not be blank");
		}
		if (prompt.length() > MAX_CONTENT_CHARS) {
			return invalid("Prompt exceeds 100000 characters");
		}
		List<String> providerIds = new ArrayList<>(properties.getProviders().keySet());
		boolean shortPrompt = prompt.length() < properties.getShortPromptLimit();
		String providerId = shortPrompt ? providerIds.get(0) : providerIds.get(1);
		Provider provider = properties.getProviders().get(providerId);
		log.info("Prompt length {} routes to provider {}", prompt.length(), providerId);
		return dispatch(copy, prompt, providerId, provider);
	}

	private ResponseEntity<JsonNode> dispatch(ObjectNode inbound, String prompt, String providerId, Provider provider) {
		String key = cacheKey(prompt, inbound);
		var cached = cache.get(key);
		if (cached.isPresent()) {
			try {
				JsonNode body = mapper.readTree(cached.get().body().getBytes(StandardCharsets.UTF_8));
				log.info("Cache hit for prompt length {} from {}", prompt.length(), cached.get().provider());
				return respond(200, body, cached.get().provider(), "hit", false, BigDecimal.ZERO);
			}
			catch (JacksonException exception) {
				log.warn("Dropping an unreadable cache entry");
			}
		}

		if (provider == null || !provider.isConfigured()) {
			return fail(503, "provider_not_configured", "provider_not_configured",
					"Provider '" + providerId + "' has no API key. Set the matching environment variable and restart.");
		}
		URI uri;
		try {
			uri = ProviderEndpoints.chat(provider);
		}
		catch (GatewayException exception) {
			return fail(500, "provider_misconfigured", "provider_misconfigured", "Provider '" + providerId + "' is misconfigured");
		}
		UpstreamResponse response;
		try {
			log.info("Forwarding prompt length {} to provider {} at host {}", prompt.length(), providerId, uri.getHost());
			response = upstream.postJson(uri, provider.getApiKey(), outbound(inbound, prompt, provider.getModel()));
		}
		catch (GatewayException exception) {
			log.warn("Provider {} failed ({})", providerId, exception.getCode());
			return fail(502, "upstream_error", "upstream_error", "Could not reach provider '" + providerId + "'");
		}
		if (response.status() < 200 || response.status() >= 300) {
			log.info("Provider {} returned {}", providerId, response.status());
			return fail(502, "upstream_error", "upstream_error", "Provider '" + providerId + "' rejected the prompt");
		}
		JsonNode parsed;
		try {
			parsed = parseUpstream(response.body());
		}
		catch (GatewayException exception) {
			return fail(502, "upstream_error", "upstream_invalid", "Provider '" + providerId + "' returned an unusable body");
		}
		String label = providerId + "/" + provider.getModel();
		BigDecimal cost = costFor(provider.getModel(), parsed);
		if (parsed.path("choices").isArray() && !parsed.path("choices").isEmpty()) {
			cache.put(key, new ExactCompletionCache.Entry(parsed.toString(), label));
		}
		log.info("Served prompt length {} with provider {}", prompt.length(), label);
		return respond(200, parsed, label, "miss", false, cost);
	}

	private ResponseEntity<JsonNode> validate(ObjectNode body) {
		JsonNode prompt = body.get("prompt");
		if (prompt != null && !prompt.isNull() && !prompt.isTextual()) {
			return invalid("Field 'prompt' must be a string");
		}
		JsonNode messages = body.get("messages");
		if (messages != null && !messages.isNull() && !messages.isArray()) {
			return invalid("Field 'messages' must be an array");
		}
		if (messages != null && messages.isArray()) {
			if (messages.isEmpty() && (prompt == null || prompt.isNull())) {
				return invalid("Field 'messages' must be a non-empty array");
			}
			if (messages.size() > MAX_MESSAGES) {
				return invalid("Field 'messages' accepts at most 100 messages");
			}
			for (JsonNode message : messages) {
				if (message == null || !message.isObject()) {
					return invalid("Each message must be an object");
				}
				JsonNode role = message.get("role");
				if (role == null || !role.isTextual() || !ROLES.contains(role.asText())) {
					return invalid("Each message role must be system, user, assistant, or tool");
				}
				JsonNode content = message.get("content");
				if (content == null || !content.isTextual()) {
					return invalid("Each message content must be a string");
				}
				if (content.asText().length() > MAX_CONTENT_CHARS) {
					return invalid("Message content exceeds 100000 characters");
				}
			}
		}
		if (body.has("temperature")) {
			JsonNode temperature = body.get("temperature");
			if (!temperature.isNumber()) {
				return invalid("Field 'temperature' must be a number");
			}
			double value = temperature.asDouble();
			if (value < 0 || value > 2) {
				return invalid("Field 'temperature' must be between 0 and 2");
			}
		}
		if (body.has("max_tokens")) {
			JsonNode maxTokens = body.get("max_tokens");
			if (!maxTokens.isIntegralNumber() || maxTokens.asInt() < 1 || maxTokens.asInt() > 32_000) {
				return invalid("Field 'max_tokens' must be an integer from 1 to 32000");
			}
		}
		JsonNode stream = body.get("stream");
		if (stream != null && !stream.isNull()) {
			if (!stream.isBoolean()) {
				return invalid("Field 'stream' must be a boolean");
			}
			if (stream.asBoolean()) {
				return fail(400, "invalid_request_error", "streaming_unsupported",
						"Streaming is not enabled. Send the request with stream set to false.");
			}
		}
		return null;
	}

	private String readPrompt(ObjectNode body) {
		JsonNode prompt = body.get("prompt");
		if (prompt != null && prompt.isTextual()) {
			return prompt.asText();
		}
		JsonNode messages = body.get("messages");
		if (messages == null || !messages.isArray()) {
			return null;
		}
		String lastUser = null;
		for (JsonNode message : messages) {
			if (message != null && message.isObject() && "user".equals(message.path("role").asText())
					&& message.path("content").isTextual()) {
				lastUser = message.path("content").asText();
			}
		}
		return lastUser;
	}

	private ObjectNode outbound(ObjectNode inbound, String prompt, String model) {
		ObjectNode outbound = mapper.createObjectNode();
		outbound.put("model", model);
		boolean promptSupplied = inbound.has("prompt") && inbound.get("prompt").isTextual();
		JsonNode messages = inbound.get("messages");
		if (!promptSupplied && messages != null && messages.isArray() && !messages.isEmpty()) {
			outbound.set("messages", messages);
		}
		else {
			ObjectNode message = outbound.putArray("messages").addObject();
			message.put("role", "user");
			message.put("content", prompt);
		}
		if (inbound.has("temperature")) {
			outbound.set("temperature", inbound.get("temperature"));
		}
		if (inbound.has("max_tokens")) {
			outbound.set("max_tokens", inbound.get("max_tokens"));
		}
		return outbound;
	}

	private String cacheKey(String prompt, ObjectNode body) {
		ObjectNode key = mapper.createObjectNode();
		key.put("prompt", prompt);
		if (body.has("messages") && !(body.has("prompt") && body.get("prompt").isTextual())) {
			key.set("messages", body.get("messages"));
		}
		if (body.has("temperature")) {
			key.set("temperature", body.get("temperature"));
		}
		if (body.has("max_tokens")) {
			key.set("max_tokens", body.get("max_tokens"));
		}
		return key.toString();
	}

	private BigDecimal costFor(String model, JsonNode body) {
		TokenPrice price = properties.getPricing().get(model);
		BigDecimal input = price == null ? BigDecimal.ZERO : price.inputPerMillion();
		BigDecimal output = price == null ? BigDecimal.ZERO : price.outputPerMillion();
		JsonNode usage = body.get("usage");
		int prompt = 0;
		int completion = 0;
		if (usage != null && usage.isObject()) {
			prompt = usage.path("prompt_tokens").asInt(0);
			completion = usage.path("completion_tokens").asInt(0);
		}
		return RequestCost.of(prompt, completion, input, output);
	}

	private JsonNode parseUpstream(byte[] body) {
		if (body == null || body.length == 0) {
			throw new GatewayException(502, "upstream_invalid", "Upstream returned an empty body");
		}
		try {
			JsonNode parsed = mapper.readTree(body);
			if (parsed == null || parsed.isNull() || !parsed.isObject()) {
				throw new GatewayException(502, "upstream_invalid", "Upstream returned an empty body");
			}
			return parsed;
		}
		catch (JacksonException exception) {
			throw new GatewayException(502, "upstream_invalid", "Upstream returned a non-JSON body");
		}
	}

	private void requireTarget(String alias, String providerId, String model) {
		if (providerId == null || !ALIAS.matcher(providerId).matches()) {
			throw new IllegalStateException("Alias '" + alias + "' has an invalid provider");
		}
		if (!properties.getProviders().containsKey(providerId)) {
			throw new IllegalStateException("Alias '" + alias + "' references unknown provider '" + providerId + "'");
		}
		if (model == null || !MODEL_NAME.matcher(model).matches() || model.contains("..")) {
			throw new IllegalStateException("Alias '" + alias + "' has an invalid model name");
		}
	}

	private static void requirePrice(String model, String raw) {
		if (raw == null || raw.isBlank()) {
			throw new IllegalStateException("Invalid price for model '" + model + "'");
		}
		try {
			if (new BigDecimal(raw.trim()).signum() < 0) {
				throw new IllegalStateException("Negative price for model '" + model + "'");
			}
		}
		catch (NumberFormatException exception) {
			throw new IllegalStateException("Invalid price for model '" + model + "'");
		}
	}

	private ResponseEntity<JsonNode> invalid(String message) {
		return fail(400, "invalid_request_error", "invalid_request", message);
	}

	private ResponseEntity<JsonNode> fail(int status, String type, String code, String message) {
		ObjectNode root = mapper.createObjectNode();
		ObjectNode error = root.putObject("error");
		error.put("message", message);
		error.put("type", type);
		error.put("code", code);
		return respond(status, root, "none", "miss", false, BigDecimal.ZERO);
	}

	private ResponseEntity<JsonNode> respond(int status, JsonNode body, String provider, String cache, boolean fallback,
			BigDecimal cost) {
		HttpHeaders headers = new HttpHeaders();
		PrismHeaders.apply(headers, provider, cache, fallback, RequestCost.formatUsd(cost));
		return ResponseEntity.status(status).headers(headers).contentType(MediaType.APPLICATION_JSON).body(body);
	}

}

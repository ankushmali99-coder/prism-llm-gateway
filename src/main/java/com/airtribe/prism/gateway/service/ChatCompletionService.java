package com.airtribe.prism.gateway.service;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Service;

import com.airtribe.prism.gateway.cache.CacheHit;
import com.airtribe.prism.gateway.cache.CacheScope;
import com.airtribe.prism.gateway.cache.SemanticCache;
import com.airtribe.prism.gateway.catalog.AliasConfig;
import com.airtribe.prism.gateway.catalog.CatalogSeeder;
import com.airtribe.prism.gateway.catalog.GatewayConfig;
import com.airtribe.prism.gateway.config.PrismSettings;
import com.airtribe.prism.gateway.dispatch.Dispatcher;
import com.airtribe.prism.gateway.dispatch.Dispatcher.DispatchResult;
import com.airtribe.prism.gateway.error.InvalidRequest;
import com.airtribe.prism.gateway.error.ModelNotFound;
import com.airtribe.prism.gateway.error.PrismException;
import com.airtribe.prism.gateway.error.Upstream;
import com.airtribe.prism.gateway.limits.LimitsService;
import com.airtribe.prism.gateway.limits.LimitsService.Tenant;
import com.airtribe.prism.gateway.routing.Classifier;
import com.airtribe.prism.gateway.routing.Classifier.Turn;
import com.airtribe.prism.gateway.routing.Decision;
import com.airtribe.prism.gateway.money.CostFormatter;
import com.airtribe.prism.gateway.money.PriceTable;
import com.airtribe.prism.gateway.money.TokenCost;
import com.airtribe.prism.gateway.provider.ChatResponse;
import com.airtribe.prism.gateway.util.PrismHeaders;

import jakarta.servlet.http.HttpServletRequest;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

@Service
public class ChatCompletionService {

	private static final Logger log = LoggerFactory.getLogger(ChatCompletionService.class);

	private final LimitsService limits;

	private final PriceTable prices;

	private final Dispatcher dispatcher;

	private final CatalogSeeder catalog;

	private final RequestLogStore requestLogs;

	private final PrismSettings settings;

	private final Classifier classifier;

	private final SemanticCache semanticCache;

	private final JsonMapper mapper = JsonMapper.builder().build();

	public ChatCompletionService(LimitsService limits, PriceTable prices, Dispatcher dispatcher, CatalogSeeder catalog,
			RequestLogStore requestLogs, PrismSettings settings, Classifier classifier, SemanticCache semanticCache) {
		this.limits = limits;
		this.prices = prices;
		this.dispatcher = dispatcher;
		this.catalog = catalog;
		this.requestLogs = requestLogs;
		this.settings = settings;
		this.classifier = classifier;
		this.semanticCache = semanticCache;
	}

	public Prepared complete(String authorization, JsonNode body, HttpServletRequest request) {
		CompletionTrace trace = new CompletionTrace();
		request.setAttribute(CompletionTrace.ATTRIBUTE, trace);
		long started = System.nanoTime();
		Tenant tenant = null;
		try {
			tenant = limits.authenticate(authorization);
			trace.virtualKey = tenant.virtualKey();
			validate(body, trace);
			List<String> chain = isAuto(trace.requestedModel) ? null : resolve(trace.requestedModel);
			limits.checkAllowlist(tenant, trace.requestedModel);
			limits.consumeRateLimit(tenant);
			String cacheModel = trace.requestedModel;
			if (isAuto(trace.requestedModel)) {
				Decision decision = classifier.classifyMessages(turns(body.get("messages")));
				cacheModel = tierAlias(trace.requestedModel, decision.tier());
				chain = dispatcher.resolveChain(cacheModel);
				trace.routedTier = decision.tier();
				trace.routedReason = decision.reason();
			}
			CacheScope scope = tenant.cacheEnabled()
					? semanticCache.buildScope(tenant.virtualKey(), cacheModel, body.get("messages"))
					: null;
			if (scope != null && tenant.cacheSimilarityThreshold() != null) {
				Optional<CacheHit> hit = semanticCache.lookup(scope, tenant.cacheSimilarityThreshold());
				if (hit.isPresent()) {
					if (streaming(body)) {
						return streamHit(trace, tenant, body, scope, hit.get(), started);
					}
					return new Json(cached(trace, tenant, hit.get()));
				}
			}
			String primary = chain.get(0);
			int completionCap = completionCap(body);
			BigDecimal estimate = prices.costUsd(primary, estimatePromptTokens(body.get("messages")), completionCap);
			trace.reservation = limits.reserveBudget(tenant, estimate);
			trace.reserved = true;
			if (streaming(body)) {
				return openUpstream(trace, tenant, body, scope, chain, estimate, started);
			}
			DispatchResult result = dispatcher.complete(chain, body);
			ChatResponse.Usage usage = result.response().usage();
			BigDecimal cost = prices.costUsd(result.model(), usage.promptTokens(), usage.completionTokens());
			limits.settle(tenant, trace.reservation, cost, usage.promptTokens(), usage.completionTokens(), false);
			trace.settled = true;
			trace.provider = result.provider();
			trace.resolvedModel = result.model();
			trace.fallback = result.fallback();
			trace.retries = result.retries();
			trace.attemptTrail = mapper.writeValueAsString(result.trail());
			trace.promptTokens = usage.promptTokens();
			trace.completionTokens = usage.completionTokens();
			trace.cost = cost;
			trace.statusCode = 200;
			trace.outcome = "ok";
			trace.cacheResult = "miss";
			JsonNode response = responseBody(result);
			if (scope != null && cacheable(body)) {
				semanticCache.store(scope, response, usage.promptTokens(), usage.completionTokens());
			}
			return new Json(new Completed(response, headers(trace)));
		}
		catch (PrismException ex) {
			trace.statusCode = ex.status();
			trace.errorCode = ex.code();
			trace.outcome = outcome(ex);
			if (trace.virtualKey == null) {
				trace.virtualKey = RequestLogStore.truncateKey(LimitsService.bearerToken(authorization));
			}
			if (trace.cost == null) {
				trace.cost = TokenCost.zero();
			}
			throw ex;
		}
		finally {
			if (!trace.deferLog) {
				trace.latencyMs = (int) Math.min(Integer.MAX_VALUE, (System.nanoTime() - started) / 1_000_000L);
				if (tenant != null && trace.reserved && !trace.settled) {
					try {
						limits.release(tenant, trace.reservation);
					}
					catch (RuntimeException ex) {
						log.warn("Could not release a budget reservation ({})", ex.getClass().getSimpleName());
					}
				}
				requestLogs.insert(trace);
			}
		}
	}

	public void writeStream(StreamSession session, java.io.OutputStream output) {
		new StreamPump(limits, prices, requestLogs, semanticCache, mapper).pump(session, output);
	}

	private void validate(JsonNode body, CompletionTrace trace) {
		if (body == null || !body.isObject()) {
			throw new InvalidRequest("Request body must be a JSON object.");
		}
		JsonNode model = body.get("model");
		if (model == null || !model.isString() || model.asString().isBlank()) {
			throw new InvalidRequest("Field 'model' is required.");
		}
		trace.requestedModel = model.asString();
		JsonNode messages = body.get("messages");
		if (messages == null || !messages.isArray() || messages.isEmpty()) {
			throw new InvalidRequest("Field 'messages' must be a non-empty list.");
		}
		for (JsonNode message : messages) {
			if (!message.isObject() || !message.path("role").isString() || message.path("role").asString().isBlank()
					|| !message.path("content").isString()) {
				throw new InvalidRequest("Each message needs a role and a string content.");
			}
		}
		JsonNode stream = body.get("stream");
		if (stream != null && !stream.isNull() && !stream.isBoolean()) {
			throw new InvalidRequest("Field 'stream' must be a boolean.");
		}
		JsonNode temperature = body.get("temperature");
		if (temperature != null && !temperature.isNull() && !temperature.isNumber()) {
			throw new InvalidRequest("Field 'temperature' must be a number.");
		}
		JsonNode maxTokens = body.get("max_tokens");
		if (maxTokens != null && !maxTokens.isNull() && !maxTokens.isNumber()) {
			throw new InvalidRequest("Field 'max_tokens' must be a number.");
		}
	}

	private List<String> resolve(String requested) {
		GatewayConfig config = catalog.gatewayConfig();
		if (config == null) {
			throw new IllegalStateException("Gateway config is not loaded");
		}
		AliasConfig alias = config.modelAliases().get(requested);
		if (alias != null && alias.routesByDifficulty()) {
			return List.of(requested);
		}
		try {
			return dispatcher.resolveChain(requested);
		}
		catch (IllegalArgumentException ex) {
			throw new ModelNotFound(requested);
		}
	}

	private Prepared streamHit(CompletionTrace trace, Tenant tenant, JsonNode body, CacheScope scope, CacheHit hit,
			long started) {
		trace.provider = "cache";
		trace.cacheResult = "hit";
		trace.fallback = false;
		trace.resolvedModel = hit.body().path("model").asString(null);
		trace.cost = TokenCost.zero();
		trace.deferLog = true;
		StreamSession session = new StreamSession(trace, tenant, body, scope, false, includeUsage(body), true, hit, null,
				started);
		return new Events(session, streamHeaders(trace, TokenCost.zero(), false));
	}

	private Prepared openUpstream(CompletionTrace trace, Tenant tenant, JsonNode body, CacheScope scope, List<String> chain,
			BigDecimal estimate, long started) {
		com.airtribe.prism.gateway.dispatch.Dispatcher.OpenedStream opened = dispatcher.openStream(chain, body);
		try {
			trace.provider = opened.provider();
			trace.resolvedModel = opened.model();
			trace.fallback = opened.fallback();
			trace.retries = opened.retries();
			trace.attemptTrail = mapper.writeValueAsString(opened.trail());
			trace.cacheResult = "miss";
			trace.deferLog = true;
			StreamSession session = new StreamSession(trace, tenant, body, scope, cacheable(body), includeUsage(body), false,
					null, opened, started);
			return new Events(session, streamHeaders(trace, estimate, true));
		}
		catch (RuntimeException ex) {
			opened.handle().close();
			trace.deferLog = false;
			throw ex;
		}
	}

	private static boolean streaming(JsonNode body) {
		JsonNode stream = body.get("stream");
		return stream != null && stream.isBoolean() && stream.asBoolean();
	}

	private static boolean includeUsage(JsonNode body) {
		JsonNode options = body.get("stream_options");
		return options != null && options.isObject() && options.path("include_usage").asBoolean(false);
	}

	private static HttpHeaders streamHeaders(CompletionTrace trace, BigDecimal shownCost, boolean estimated) {
		HttpHeaders headers = new HttpHeaders();
		PrismHeaders.apply(headers, trace.provider, trace.cacheResult, trace.fallback, CostFormatter.format(shownCost));
		headers.set(PrismHeaders.COST_ESTIMATED, estimated ? "true" : "false");
		headers.setCacheControl("no-cache");
		headers.set("X-Accel-Buffering", "no");
		headers.set(HttpHeaders.CONTENT_ENCODING, "identity");
		if (trace.routedTier != null && !trace.routedTier.isBlank()) {
			headers.set(PrismHeaders.ROUTED_TO, trace.routedTier);
		}
		return headers;
	}

	private Completed cached(CompletionTrace trace, Tenant tenant, CacheHit hit) {
		trace.provider = "cache";
		trace.cacheResult = "hit";
		trace.fallback = false;
		trace.cost = TokenCost.zero();
		trace.promptTokens = hit.promptTokens();
		trace.completionTokens = hit.completionTokens();
		trace.resolvedModel = hit.body().path("model").asString(null);
		trace.statusCode = 200;
		trace.outcome = "cache_hit";
		limits.settle(tenant, BigDecimal.ZERO, TokenCost.zero(), 0, 0, true);
		trace.settled = true;
		return new Completed(hit.body(), headers(trace));
	}

	private String tierAlias(String requested, String tier) {
		GatewayConfig config = catalog.gatewayConfig();
		AliasConfig alias = config == null ? null : config.modelAliases().get(requested);
		if (alias == null || alias.routeByDifficulty() == null) {
			throw new InvalidRequest("Automatic routing is not configured.");
		}
		String key = "smart".equals(tier) ? "complex" : "simple";
		String target = alias.routeByDifficulty().get(key);
		if (target == null || target.isBlank()) {
			throw new InvalidRequest("Automatic routing is not configured.");
		}
		return target;
	}

	private boolean cacheable(JsonNode body) {
		JsonNode temperature = body.get("temperature");
		if (temperature == null || temperature.isNull()) {
			return true;
		}
		return temperature.asDouble() < settings.getCacheTemperatureLimit();
	}

	private static List<Turn> turns(JsonNode messages) {
		List<Turn> turns = new ArrayList<>();
		for (JsonNode message : messages) {
			turns.add(new Turn(message.path("role").asString(""), message.path("content").asString("")));
		}
		return turns;
	}

	private boolean isAuto(String requested) {
		GatewayConfig config = catalog.gatewayConfig();
		AliasConfig alias = config == null ? null : config.modelAliases().get(requested);
		return alias != null && alias.routesByDifficulty();
	}

	private int completionCap(JsonNode body) {
		JsonNode maxTokens = body.get("max_tokens");
		if (maxTokens != null && maxTokens.isNumber() && maxTokens.asInt() > 0) {
			return maxTokens.asInt();
		}
		return settings.getDefaultCompletionTokens();
	}

	static int estimatePromptTokens(JsonNode messages) {
		int tokens = 0;
		for (JsonNode message : messages) {
			String content = message.path("content").asString("");
			if (content.isBlank()) {
				tokens++;
			}
			else {
				tokens += content.trim().split("\\s+").length;
			}
		}
		return Math.max(1, tokens);
	}

	private JsonNode responseBody(DispatchResult result) {
		JsonNode upstream = result.response().body();
		if (upstream != null && upstream.isObject()) {
			ObjectNode copy = (ObjectNode) mapper.readTree(mapper.writeValueAsBytes(upstream));
			copy.put("model", result.model());
			return copy;
		}
		throw new Upstream("Provider '" + result.provider() + "' returned an unusable body");
	}

	private static HttpHeaders headers(CompletionTrace trace) {
		HttpHeaders headers = new HttpHeaders();
		PrismHeaders.apply(headers, trace.provider, trace.cacheResult, trace.fallback, CostFormatter.format(trace.cost));
		if (trace.routedTier != null && !trace.routedTier.isBlank()) {
			headers.set(PrismHeaders.ROUTED_TO, trace.routedTier);
		}
		return headers;
	}

	private static String outcome(PrismException exception) {
		return switch (exception) {
			case com.airtribe.prism.gateway.error.Authentication ignored -> "rejected_auth";
			case com.airtribe.prism.gateway.error.ModelNotAllowed ignored -> "rejected_allowlist";
			case com.airtribe.prism.gateway.error.RateLimit ignored -> "rejected_rate_limit";
			case com.airtribe.prism.gateway.error.BudgetExceeded ignored -> "rejected_budget";
			case com.airtribe.prism.gateway.error.ModelNotFound ignored -> "rejected_not_found";
			case com.airtribe.prism.gateway.error.InvalidRequest ignored -> "rejected_request";
			case com.airtribe.prism.gateway.error.Upstream ignored -> "upstream_error";
		};
	}

	public record Completed(JsonNode body, HttpHeaders headers) {
	}

	public sealed interface Prepared permits Json, Events {
	}

	public record Json(Completed completed) implements Prepared {
	}

	public record Events(StreamSession session, HttpHeaders headers) implements Prepared {
	}

}

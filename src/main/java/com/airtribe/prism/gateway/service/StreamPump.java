package com.airtribe.prism.gateway.service;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.airtribe.prism.gateway.cache.SemanticCache;
import com.airtribe.prism.gateway.dispatch.Dispatcher.OpenedStream;
import com.airtribe.prism.gateway.limits.LimitsService;
import com.airtribe.prism.gateway.limits.LimitsService.Tenant;
import com.airtribe.prism.gateway.money.CostFormatter;
import com.airtribe.prism.gateway.money.PriceTable;
import com.airtribe.prism.gateway.money.TokenCost;
import com.airtribe.prism.gateway.provider.ProviderTimeout;
import com.airtribe.prism.gateway.provider.StreamHandle;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Forwards one upstream SSE stream, or replays a cache hit. The first upstream event was already
 * read on the controller thread, so this pump never fails over.
 */
final class StreamPump {

	private static final Logger log = LoggerFactory.getLogger(StreamPump.class);

	private static final byte[] ERROR_EVENT = """
			data: {"error":{"message":"The upstream stream failed.","type":"upstream_error","code":"upstream_error"}}

			""".getBytes(StandardCharsets.UTF_8);

	private final LimitsService limits;

	private final PriceTable prices;

	private final RequestLogStore requestLogs;

	private final SemanticCache semanticCache;

	private final JsonMapper mapper;

	StreamPump(LimitsService limits, PriceTable prices, RequestLogStore requestLogs, SemanticCache semanticCache,
			JsonMapper mapper) {
		this.limits = limits;
		this.prices = prices;
		this.requestLogs = requestLogs;
		this.semanticCache = semanticCache;
		this.mapper = mapper;
	}

	void pump(StreamSession session, OutputStream output) {
		CompletionTrace trace = session.trace();
		StringBuilder text = new StringBuilder();
		UsageCapture usage = new UsageCapture();
		String outcome = "completed";
		boolean clean = false;
		StreamHandle handle = session.opened() == null ? null : session.opened().handle();
		try {
			if (session.cacheHit()) {
				clean = writeReplay(output, session, text, usage);
			}
			else {
				clean = writeUpstream(output, session, handle, text, usage);
			}
			if (clean && session.cacheHit()) {
				outcome = "cache_hit";
			}
		}
		catch (ClientGone ex) {
			outcome = "client_disconnected";
		}
		catch (ProviderTimeout ex) {
			outcome = "upstream_error_midstream";
			writeFailure(output, usage, session, text);
		}
		catch (IOException ex) {
			outcome = "upstream_error_midstream";
			writeFailure(output, usage, session, text);
		}
		finally {
			if (handle != null) {
				handle.close();
			}
			finish(session, text, usage, outcome, clean);
		}
	}

	private boolean writeReplay(OutputStream output, StreamSession session, StringBuilder text, UsageCapture usage)
			throws IOException {
		JsonNode stored = session.hit().body();
		String content = stored.path("choices").path(0).path("message").path("content").asString("");
		usage.saw = true;
		usage.promptTokens = session.hit().promptTokens();
		usage.completionTokens = session.hit().completionTokens();
		String id = stored.path("id").asString("chatcmpl-cache");
		long created = stored.path("created").asLong(0);
		String model = stored.path("model").asString(session.trace().resolvedModel);
		try {
			writeLine(output, data(chunk(id, created, model, roleDelta(), null, false, session.includeUsage())));
			if (!content.isBlank()) {
				for (String word : content.trim().split("\\s+")) {
					text.append(word).append(' ');
					writeLine(output, data(chunk(id, created, model, contentDelta(word + " "), null, false, session.includeUsage())));
				}
			}
			ObjectNode done = chunk(id, created, model, mapper.createObjectNode(), "stop", false, false);
			if (session.includeUsage()) {
				ObjectNode usageNode = done.putObject("usage");
				usageNode.put("prompt_tokens", usage.promptTokens);
				usageNode.put("completion_tokens", usage.completionTokens);
				usageNode.put("total_tokens", usage.promptTokens + usage.completionTokens);
			}
			writeLine(output, data(done));
			writeLine(output, "");
			end(output, cost(session, usage, text));
			return true;
		}
		catch (IOException ex) {
			session.trace().outcome = "client_disconnected";
			throw new ClientGone(ex);
		}
	}

	private boolean writeUpstream(OutputStream output, StreamSession session, StreamHandle handle, StringBuilder text,
			UsageCapture usage) throws IOException {
		LineReader reader = new LineReader(session.opened().firstFrame(), handle);
		String line;
		while ((line = reader.readLine()) != null) {
			if (isDone(line)) {
				try {
					end(output, cost(session, usage, text));
				}
				catch (IOException ex) {
					session.trace().outcome = "client_disconnected";
					throw new ClientGone(ex);
				}
				return true;
			}
			String forwarded = forward(line, session.includeUsage(), text, usage);
			try {
				writeLine(output, forwarded);
			}
			catch (IOException ex) {
				session.trace().outcome = "client_disconnected";
				throw new ClientGone(ex);
			}
		}
		try {
			end(output, cost(session, usage, text));
		}
		catch (IOException ex) {
			session.trace().outcome = "client_disconnected";
			throw new ClientGone(ex);
		}
		return true;
	}

	private void writeFailure(OutputStream output, UsageCapture usage, StreamSession session, StringBuilder text) {
		try {
			output.write(ERROR_EVENT);
			output.flush();
			end(output, cost(session, usage, text));
		}
		catch (IOException ignored) {
			// The client is already gone, or the socket died with the provider.
		}
	}

	private void end(OutputStream output, BigDecimal cost) throws IOException {
		writeLine(output, ": prism-cost-usd=" + CostFormatter.format(cost));
		writeLine(output, "data: [DONE]");
		writeLine(output, "");
	}

	private String forward(String line, boolean includeUsage, StringBuilder text, UsageCapture usage) {
		String trimmed = line.trim();
		if (!trimmed.startsWith("data:")) {
			return line;
		}
		String payload = trimmed.substring(5).trim();
		if (payload.isEmpty() || payload.equals("[DONE]") || payload.charAt(0) != '{') {
			return line;
		}
		JsonNode node;
		try {
			node = mapper.readTree(payload);
		}
		catch (RuntimeException ex) {
			return line;
		}
		JsonNode usageNode = node.get("usage");
		if (usageNode != null && usageNode.isObject()) {
			usage.saw = true;
			usage.promptTokens = usageNode.path("prompt_tokens").asLong(0);
			usage.completionTokens = usageNode.path("completion_tokens").asLong(0);
		}
		JsonNode delta = node.path("choices").path(0).path("delta").path("content");
		if (delta.isString()) {
			text.append(delta.asString());
		}
		if (usageNode != null && !includeUsage && node instanceof ObjectNode object) {
			object.remove("usage");
			return "data: " + mapper.writeValueAsString(object);
		}
		return line;
	}

	private BigDecimal cost(StreamSession session, UsageCapture usage, StringBuilder text) {
		if (session.cacheHit()) {
			return TokenCost.zero();
		}
		long prompt = usage.saw ? usage.promptTokens : ChatCompletionService.estimatePromptTokens(session.body().get("messages"));
		long completion = usage.saw ? usage.completionTokens : words(text.toString());
		usage.promptTokens = prompt;
		usage.completionTokens = completion;
		String model = session.trace().resolvedModel;
		return prices.costUsd(model, prompt, completion);
	}

	private void finish(StreamSession session, StringBuilder text, UsageCapture usage, String outcome, boolean clean) {
		CompletionTrace trace = session.trace();
		if (trace.outcome == null || !"client_disconnected".equals(trace.outcome)) {
			trace.outcome = outcome;
		}
		else {
			outcome = "client_disconnected";
		}
		BigDecimal cost = cost(session, usage, text);
		trace.promptTokens = usage.promptTokens;
		trace.completionTokens = usage.completionTokens;
		trace.cost = cost;
		trace.statusCode = 200;
		if ("upstream_error_midstream".equals(outcome)) {
			trace.errorCode = "upstream_error";
		}
		trace.latencyMs = (int) Math.min(Integer.MAX_VALUE, (System.nanoTime() - session.startedNanos()) / 1_000_000L);
		try {
			if (session.cacheHit()) {
				limits.settle(session.tenant(), BigDecimal.ZERO, TokenCost.zero(), 0, 0, true);
			}
			else {
				limits.settle(session.tenant(), trace.reservation, cost, usage.promptTokens, usage.completionTokens, false);
			}
			trace.settled = true;
		}
		catch (RuntimeException ex) {
			log.warn("Could not settle a streamed request ({})", ex.getClass().getSimpleName());
			if (trace.reserved && !trace.settled) {
				try {
					limits.release(session.tenant(), trace.reservation);
				}
				catch (RuntimeException release) {
					log.warn("Could not release a budget reservation ({})", release.getClass().getSimpleName());
				}
			}
		}
		if (clean && !session.cacheHit() && session.scope() != null && session.cacheable()) {
			semanticCache.store(session.scope(), storedCompletion(session, text.toString(), usage), usage.promptTokens,
					usage.completionTokens);
		}
		requestLogs.insert(trace);
	}

	private JsonNode storedCompletion(StreamSession session, String content, UsageCapture usage) {
		ObjectNode root = mapper.createObjectNode();
		root.put("id", "chatcmpl-stream");
		root.put("object", "chat.completion");
		root.put("created", System.currentTimeMillis() / 1000L);
		root.put("model", session.trace().resolvedModel);
		ArrayNode choices = root.putArray("choices");
		ObjectNode choice = choices.addObject();
		choice.put("index", 0);
		ObjectNode message = choice.putObject("message");
		message.put("role", "assistant");
		message.put("content", content);
		choice.put("finish_reason", "stop");
		ObjectNode usageNode = root.putObject("usage");
		usageNode.put("prompt_tokens", usage.promptTokens);
		usageNode.put("completion_tokens", usage.completionTokens);
		usageNode.put("total_tokens", usage.promptTokens + usage.completionTokens);
		return root;
	}

	private ObjectNode chunk(String id, long created, String model, ObjectNode delta, String finish, boolean withUsage,
			boolean includeUsage) {
		ObjectNode root = mapper.createObjectNode();
		root.put("id", id);
		root.put("object", "chat.completion.chunk");
		root.put("created", created);
		root.put("model", model);
		ArrayNode choices = root.putArray("choices");
		ObjectNode choice = choices.addObject();
		choice.put("index", 0);
		choice.set("delta", delta);
		if (finish == null) {
			choice.putNull("finish_reason");
		}
		else {
			choice.put("finish_reason", finish);
		}
		if (withUsage && includeUsage) {
			ObjectNode usage = root.putObject("usage");
			usage.put("prompt_tokens", 0);
			usage.put("completion_tokens", 0);
			usage.put("total_tokens", 0);
		}
		return root;
	}

	private ObjectNode roleDelta() {
		ObjectNode delta = mapper.createObjectNode();
		delta.put("role", "assistant");
		delta.put("content", "");
		return delta;
	}

	private ObjectNode contentDelta(String content) {
		ObjectNode delta = mapper.createObjectNode();
		delta.put("content", content);
		return delta;
	}

	private String data(ObjectNode node) {
		if (node.has("usage") && node.path("usage").path("prompt_tokens").asLong() == 0 && node.has("choices")) {
			// Filled by the caller when replaying a hit. The zero placeholder is replaced below.
		}
		return "data: " + mapper.writeValueAsString(node);
	}

	private static boolean isDone(String line) {
		String trimmed = line.trim();
		return trimmed.startsWith("data:") && "[DONE]".equals(trimmed.substring(5).trim());
	}

	private static void writeLine(OutputStream output, String line) throws IOException {
		output.write(line.getBytes(StandardCharsets.UTF_8));
		output.write('\n');
		output.flush();
	}

	private static int words(String text) {
		if (text == null || text.isBlank()) {
			return 0;
		}
		return text.trim().split("\\s+").length;
	}

	private static final class UsageCapture {

		private boolean saw;

		private long promptTokens;

		private long completionTokens;

	}

	private static final class ClientGone extends IOException {

		private ClientGone(IOException cause) {
			super(cause);
		}

	}

	private static final class LineReader {

		private final InputStream prefix;

		private final StreamHandle handle;

		private final byte[] bulk = new byte[512];

		private int bulkPos;

		private int bulkLen = -1;

		private boolean prefixDone;

		private LineReader(byte[] firstFrame, StreamHandle handle) {
			this.prefix = new ByteArrayInputStream(firstFrame == null ? new byte[0] : firstFrame);
			this.handle = handle;
		}

		private String readLine() throws IOException {
			ByteArrayOutputStream line = new ByteArrayOutputStream();
			while (true) {
				int value = read();
				if (value < 0) {
					if (line.size() == 0) {
						return null;
					}
					return strip(line);
				}
				if (value == '\n') {
					return strip(line);
				}
				line.write(value);
			}
		}

		private int read() throws IOException {
			if (!prefixDone) {
				int value = prefix.read();
				if (value >= 0) {
					return value;
				}
				prefixDone = true;
			}
			if (handle == null) {
				return -1;
			}
			if (bulkPos >= bulkLen) {
				bulkLen = handle.read(bulk, 0, bulk.length);
				bulkPos = 0;
				if (bulkLen < 0) {
					return -1;
				}
			}
			return bulk[bulkPos++] & 0xff;
		}

		private static String strip(ByteArrayOutputStream line) {
			String text = line.toString(StandardCharsets.UTF_8);
			if (text.endsWith("\r")) {
				return text.substring(0, text.length() - 1);
			}
			return text;
		}

	}

}

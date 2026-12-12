package com.airtribe.prism.gateway.phase4;

import java.util.concurrent.atomic.AtomicInteger;

import com.airtribe.prism.gateway.provider.ChatRequest;
import com.airtribe.prism.gateway.provider.ChatResponse;
import com.airtribe.prism.gateway.provider.Provider;
import com.airtribe.prism.gateway.provider.ProviderBadRequest;
import com.airtribe.prism.gateway.provider.ProviderTimeout;
import com.airtribe.prism.gateway.provider.ProviderUnavailable;
import com.airtribe.prism.gateway.provider.StreamHandle;

import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * In-memory provider for Phase 4. It never reads a credential and never calls the network.
 */
public final class ScriptedProvider implements Provider {

	private static final JsonMapper MAPPER = JsonMapper.builder().build();

	private static final byte[] SSE = (""
			+ "data: {\"id\":\"chatcmpl-phase4\",\"object\":\"chat.completion.chunk\",\"choices\":[{\"index\":0,\"delta\":{\"role\":\"assistant\",\"content\":\"\"},\"finish_reason\":null}]}\n\n"
			+ "data: {\"id\":\"chatcmpl-phase4\",\"object\":\"chat.completion.chunk\",\"choices\":[{\"index\":0,\"delta\":{\"content\":\"Hello \"},\"finish_reason\":null}]}\n\n"
			+ "data: {\"id\":\"chatcmpl-phase4\",\"object\":\"chat.completion.chunk\",\"choices\":[{\"index\":0,\"delta\":{\"content\":\"there \"},\"finish_reason\":null}]}\n\n"
			+ "data: {\"id\":\"chatcmpl-phase4\",\"object\":\"chat.completion.chunk\",\"choices\":[{\"index\":0,\"delta\":{},\"finish_reason\":\"stop\"}],\"usage\":{\"prompt_tokens\":5,\"completion_tokens\":2}}\n\n"
			+ "data: [DONE]\n\n").getBytes(java.nio.charset.StandardCharsets.UTF_8);

	private final String name;

	private final AtomicInteger calls = new AtomicInteger();

	private final AtomicInteger streamCalls = new AtomicInteger();

	private final AtomicInteger failuresLeft = new AtomicInteger();

	private volatile Mode mode = Mode.OK;

	public ScriptedProvider(String name) {
		this.name = name;
	}

	public void reset() {
		calls.set(0);
		streamCalls.set(0);
		failuresLeft.set(0);
		mode = Mode.OK;
	}

	public void mode(Mode mode) {
		this.mode = mode == null ? Mode.OK : mode;
	}

	public void failTimesThenSucceed(int times) {
		mode = Mode.FAIL_THEN_OK;
		failuresLeft.set(times);
	}

	public int calls() {
		return calls.get();
	}

	public int streamCalls() {
		return streamCalls.get();
	}

	@Override
	public String name() {
		return name;
	}

	@Override
	public ChatResponse chat(ChatRequest request) {
		calls.incrementAndGet();
		failIfNeeded();
		return success(request.model());
	}

	@Override
	public StreamHandle openStream(ChatRequest request) {
		streamCalls.incrementAndGet();
		if (mode == Mode.EMPTY_STREAM) {
			return new Bytes(new byte[0]);
		}
		failIfNeeded();
		return new Bytes(SSE);
	}

	@Override
	public boolean healthy() {
		return mode == Mode.OK;
	}

	private void failIfNeeded() {
		if (mode == Mode.FAIL_THEN_OK) {
			if (failuresLeft.getAndUpdate(value -> Math.max(0, value - 1)) > 0) {
				throw new ProviderUnavailable(name, "Provider '" + name + "' is down");
			}
			return;
		}
		switch (mode) {
			case UNAVAILABLE -> throw new ProviderUnavailable(name, "Provider '" + name + "' is down");
			case TIMEOUT -> throw new ProviderTimeout(name, "Provider '" + name + "' timed out");
			case BAD_REQUEST -> throw new ProviderBadRequest(name, 400);
			default -> {
			}
		}
	}

	private static ChatResponse success(String model) {
		ObjectNode body = MAPPER.createObjectNode();
		body.put("id", "chatcmpl-phase4");
		body.put("object", "chat.completion");
		body.put("model", model);
		ObjectNode message = body.putArray("choices").addObject().putObject("message");
		message.put("role", "assistant");
		message.put("content", "ok");
		body.putObject("usage").put("prompt_tokens", 5).put("completion_tokens", 2).put("total_tokens", 7);
		return new ChatResponse(body, new ChatResponse.Usage(5, 2));
	}

	public enum Mode {
		OK, UNAVAILABLE, TIMEOUT, BAD_REQUEST, EMPTY_STREAM, FAIL_THEN_OK
	}

	private static final class Bytes implements StreamHandle {

		private final byte[] data;

		private int position;

		private Bytes(byte[] data) {
			this.data = data;
		}

		@Override
		public int read(byte[] buffer, int offset, int length) {
			if (position >= data.length) {
				return -1;
			}
			int count = Math.min(length, data.length - position);
			System.arraycopy(data, position, buffer, offset, count);
			position += count;
			return count;
		}

		@Override
		public void close() {
		}

	}

}

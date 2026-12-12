package com.airtribe.prism.gateway.provider;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

public final class OpenAiCompatProvider implements Provider {

	private static final Logger log = LoggerFactory.getLogger(OpenAiCompatProvider.class);

	private static final JsonMapper MAPPER = JsonMapper.builder().build();

	private static final int MAX_BODY_BYTES = 2 * 1024 * 1024;

	private static final Duration FIRST_CHUNK_TIMEOUT = Duration.ofSeconds(20);

	private static final Duration IDLE_TIMEOUT = Duration.ofSeconds(20);

	private final String name;

	private final URI chatUri;

	private final URI healthUri;

	private final String apiKey;

	private final Duration totalTimeout;

	private final HttpClient httpClient;

	public OpenAiCompatProvider(String name, String baseUrl, String apiKey, Duration connectTimeout, Duration totalTimeout) {
		this.name = name;
		this.chatUri = chatUri(baseUrl);
		this.healthUri = healthUri(baseUrl);
		this.apiKey = apiKey == null ? "" : apiKey;
		this.totalTimeout = totalTimeout == null ? Duration.ofSeconds(60) : totalTimeout;
		this.httpClient = HttpClient.newBuilder()
				.connectTimeout(connectTimeout == null ? Duration.ofSeconds(10) : connectTimeout)
				.followRedirects(HttpClient.Redirect.NEVER)
				.build();
	}

	static URI chatUri(String baseUrl) {
		URI base = URI.create(baseUrl.trim());
		String path = base.getPath() == null ? "" : base.getPath();
		if (path.endsWith("/")) {
			path = path.substring(0, path.length() - 1);
		}
		String chatPath = path.endsWith("/v1") ? path + "/chat/completions" : "/v1/chat/completions";
		return URI.create(base.getScheme() + "://" + base.getRawAuthority() + chatPath);
	}

	static URI healthUri(String baseUrl) {
		URI base = URI.create(baseUrl.trim());
		return URI.create(base.getScheme() + "://" + base.getRawAuthority() + "/health");
	}

	@Override
	public String name() {
		return name;
	}

	@Override
	public ChatResponse chat(ChatRequest request) {
		HttpRequest http = HttpRequest.newBuilder(chatUri)
				.timeout(totalTimeout)
				.header("Content-Type", "application/json")
				.header("Authorization", "Bearer " + apiKey)
				.POST(HttpRequest.BodyPublishers.ofByteArray(bytes(outbound(request, false))))
				.build();
		HttpResponse<byte[]> response;
		try {
			response = httpClient.send(http, HttpResponse.BodyHandlers.ofByteArray());
		}
		catch (HttpTimeoutException ex) {
			log.warn("Provider {} timed out", name);
			throw new ProviderTimeout(name, "Provider '" + name + "' timed out");
		}
		catch (IOException ex) {
			log.warn("Provider {} unreachable ({})", name, ex.getClass().getSimpleName());
			throw new ProviderUnavailable(name, "Provider '" + name + "' is unreachable");
		}
		catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
			throw new ProviderUnavailable(name, "Provider '" + name + "' call was interrupted");
		}
		return parseChat(response.statusCode(), response.headers().firstValue("Retry-After").orElse(null), response.body());
	}

	@Override
	public StreamHandle openStream(ChatRequest request) {
		HttpRequest http = HttpRequest.newBuilder(chatUri)
				.header("Content-Type", "application/json")
				.header("Authorization", "Bearer " + apiKey)
				.POST(HttpRequest.BodyPublishers.ofByteArray(bytes(outbound(request, true))))
				.build();
		HttpResponse<InputStream> response;
		try {
			response = httpClient.send(http, HttpResponse.BodyHandlers.ofInputStream());
		}
		catch (HttpTimeoutException ex) {
			throw new ProviderTimeout(name, "Provider '" + name + "' timed out");
		}
		catch (IOException ex) {
			throw new ProviderUnavailable(name, "Provider '" + name + "' is unreachable");
		}
		catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
			throw new ProviderUnavailable(name, "Provider '" + name + "' call was interrupted");
		}
		if (response.statusCode() >= 400) {
			byte[] errorBody = readQuietly(response.body());
			throw mapped(response.statusCode(), response.headers().firstValue("Retry-After").orElse(null), errorBody);
		}
		return new WatchdogStream(name, response.body(), FIRST_CHUNK_TIMEOUT, IDLE_TIMEOUT);
	}

	@Override
	public boolean healthy() {
		HttpRequest http = HttpRequest.newBuilder(healthUri).timeout(Duration.ofSeconds(2)).GET().build();
		try {
			HttpResponse<Void> response = httpClient.send(http, HttpResponse.BodyHandlers.discarding());
			return response.statusCode() >= 200 && response.statusCode() < 300;
		}
		catch (IOException ex) {
			return false;
		}
		catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
			return false;
		}
	}

	private ChatResponse parseChat(int status, String retryAfter, byte[] body) {
		if (status >= 400) {
			throw mapped(status, retryAfter, body);
		}
		if (body == null || body.length > MAX_BODY_BYTES) {
			throw new ProviderUnavailable(name, "Provider '" + name + "' returned an unusable body");
		}
		JsonNode tree;
		try {
			tree = MAPPER.readTree(body);
		}
		catch (RuntimeException ex) {
			throw new ProviderUnavailable(name, "Provider '" + name + "' returned an unusable body");
		}
		JsonNode usage = tree.path("usage");
		long prompt = usage.path("prompt_tokens").asLong(0);
		long completion = usage.path("completion_tokens").asLong(0);
		return new ChatResponse(tree, new ChatResponse.Usage(prompt, completion));
	}

	private ProviderCallException mapped(int status, String retryAfter, byte[] ignoredBody) {
		if (status == 429) {
			return new ProviderRateLimited(name, parseRetryAfter(retryAfter));
		}
		if (status == 408 || status == 504) {
			return new ProviderTimeout(name, "Provider '" + name + "' timed out");
		}
		if (status >= 500) {
			return new ProviderUnavailable(name, "Provider '" + name + "' returned " + status);
		}
		return new ProviderBadRequest(name, status);
	}

	private static Integer parseRetryAfter(String header) {
		if (header == null || header.isBlank()) {
			return null;
		}
		try {
			return Integer.parseInt(header.trim());
		}
		catch (NumberFormatException ex) {
			return null;
		}
	}

	private ObjectNode outbound(ChatRequest request, boolean stream) {
		ObjectNode copy = (ObjectNode) MAPPER.readTree(MAPPER.writeValueAsBytes(request.body()));
		copy.put("model", request.model());
		copy.put("stream", stream);
		return copy;
	}

	private static byte[] bytes(JsonNode node) {
		return MAPPER.writeValueAsBytes(node);
	}

	private static byte[] readQuietly(InputStream in) {
		try (InputStream body = in) {
			return body.readNBytes(1024);
		}
		catch (IOException ex) {
			return new byte[0];
		}
	}

	private static final class WatchdogStream implements StreamHandle {

		private final String providerName;

		private final InputStream in;

		private final Duration firstChunk;

		private final Duration idle;

		private final ExecutorService executor;

		private boolean sawChunk;

		private WatchdogStream(String providerName, InputStream in, Duration firstChunk, Duration idle) {
			this.providerName = providerName;
			this.in = in;
			this.firstChunk = firstChunk;
			this.idle = idle;
			this.executor = Executors.newSingleThreadExecutor(task -> {
				Thread thread = new Thread(task, "prism-stream-" + providerName);
				thread.setDaemon(true);
				return thread;
			});
		}

		@Override
		public int read(byte[] buffer, int offset, int length) throws IOException {
			Future<Integer> read = executor.submit(() -> in.read(buffer, offset, length));
			Duration timeout = sawChunk ? idle : firstChunk;
			try {
				int count = read.get(timeout.toMillis(), TimeUnit.MILLISECONDS);
				if (count > 0) {
					sawChunk = true;
				}
				return count;
			}
			catch (TimeoutException ex) {
				read.cancel(true);
				close();
				throw new ProviderTimeout(providerName, sawChunk
						? "Provider '" + providerName + "' stream went idle"
						: "Provider '" + providerName + "' sent no stream data");
			}
			catch (Exception ex) {
				Throwable cause = ex.getCause() == null ? ex : ex.getCause();
				if (cause instanceof IOException io) {
					throw io;
				}
				throw new IOException(cause);
			}
		}

		@Override
		public void close() {
			executor.shutdownNow();
			try {
				in.close();
			}
			catch (IOException ignored) {
				// The caller is already finished with the stream.
			}
		}

	}

}

package com.airtribe.prism.gateway.dispatch;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import com.airtribe.prism.gateway.catalog.AliasConfig;
import com.airtribe.prism.gateway.catalog.CatalogSeeder;
import com.airtribe.prism.gateway.catalog.DegradationConfig;
import com.airtribe.prism.gateway.catalog.GatewayConfig;
import com.airtribe.prism.gateway.catalog.RetryConfig;
import com.airtribe.prism.gateway.config.PrismSettings;
import com.airtribe.prism.gateway.error.ModelNotFound;
import com.airtribe.prism.gateway.error.Upstream;
import com.airtribe.prism.gateway.provider.ChatRequest;
import com.airtribe.prism.gateway.provider.ChatResponse;
import com.airtribe.prism.gateway.provider.Provider;
import com.airtribe.prism.gateway.provider.ProviderBadRequest;
import com.airtribe.prism.gateway.provider.ProviderCallException;
import com.airtribe.prism.gateway.provider.ProviderRateLimited;
import com.airtribe.prism.gateway.provider.ProviderRegistry;
import com.airtribe.prism.gateway.provider.ProviderTimeout;
import com.airtribe.prism.gateway.provider.ProviderUnavailable;
import com.airtribe.prism.gateway.provider.StreamHandle;

import tools.jackson.databind.JsonNode;

@Component
public class Dispatcher {

	private static final int SHORT_RETRY_AFTER_SECONDS = 2;

	private final CatalogSeeder seeder;

	private final ProviderRegistry registry;

	private final Clock clock;

	private final Sleeper sleeper;

	private final boolean jitter;

	private final Map<String, Deque<Sample>> samples = new ConcurrentHashMap<>();

	@Autowired
	public Dispatcher(CatalogSeeder seeder, ProviderRegistry registry, Clock clock, PrismSettings settings) {
		this(seeder, registry, clock, millis -> {
			if (millis > 0) {
				Thread.sleep(millis);
			}
		}, settings.isRetryJitter());
	}

	Dispatcher(CatalogSeeder seeder, ProviderRegistry registry, Clock clock, Sleeper sleeper, boolean jitter) {
		this.seeder = seeder;
		this.registry = registry;
		this.clock = clock;
		this.sleeper = sleeper;
		this.jitter = jitter;
	}

	public List<String> resolveChain(String name) {
		GatewayConfig config = requiredConfig();
		AliasConfig alias = config.modelAliases().get(name);
		if (alias != null) {
			if (alias.routesByDifficulty()) {
				throw new IllegalArgumentException("auto is resolved before dispatch");
			}
			List<String> chain = new ArrayList<>();
			chain.add(alias.primary());
			if (alias.fallbacks() != null) {
				chain.addAll(alias.fallbacks());
			}
			return List.copyOf(chain);
		}
		if (registry.known(name)) {
			return List.of(name);
		}
		throw new ModelNotFound(name);
	}

	public DispatchResult complete(List<String> chain, JsonNode body) {
		RetryConfig retry = requiredConfig().retry();
		int retries = 0;
		List<Attempt> trail = new ArrayList<>();
		for (int index = 0; index < chain.size(); index++) {
			String model = chain.get(index);
			Provider provider = registry.require(model);
			if (!allow(provider.name())) {
				trail.add(new Attempt(provider.name(), model, 0, "circuit_open", null));
				continue;
			}
			for (int attempt = 1; attempt <= retry.maxAttempts(); attempt++) {
				long started = clock.millis();
				try {
					ChatResponse response = provider.chat(new ChatRequest(model, body));
					record(provider.name(), true, clock.millis() - started);
					trail.add(new Attempt(provider.name(), model, attempt, "ok", 200));
					return new DispatchResult(provider.name(), model, index > 0, retries, List.copyOf(trail), response);
				}
				catch (ProviderBadRequest ex) {
					record(provider.name(), false, clock.millis() - started);
					retries++;
					trail.add(new Attempt(provider.name(), model, attempt, "bad_request", ex.status()));
					break;
				}
				catch (ProviderTimeout | ProviderRateLimited | ProviderUnavailable ex) {
					record(provider.name(), false, clock.millis() - started);
					retries++;
					trail.add(new Attempt(provider.name(), model, attempt, resultName(ex), statusOf(ex)));
					if (attempt == retry.maxAttempts()) {
						break;
					}
					pause(delayMillis(retry, attempt, ex));
				}
			}
		}
		throw new Upstream("All providers failed");
	}

	/**
	 * Opens a stream and reads the first SSE event before returning. Failover and retries
	 * happen only in this method. After the first event is in hand, the caller must not switch providers.
	 */
	public OpenedStream openStream(List<String> chain, JsonNode body) {
		RetryConfig retry = requiredConfig().retry();
		int retries = 0;
		List<Attempt> trail = new ArrayList<>();
		for (int index = 0; index < chain.size(); index++) {
			String model = chain.get(index);
			Provider provider = registry.require(model);
			if (!allow(provider.name())) {
				trail.add(new Attempt(provider.name(), model, 0, "circuit_open", null));
				continue;
			}
			for (int attempt = 1; attempt <= retry.maxAttempts(); attempt++) {
				long started = clock.millis();
				StreamHandle handle = null;
				try {
					handle = provider.openStream(new ChatRequest(model, body));
					byte[] first = SseFrames.readFirst(handle);
					if (first.length == 0) {
						throw new ProviderUnavailable(provider.name(),
								"Provider '" + provider.name() + "' closed the stream before the first chunk");
					}
					record(provider.name(), true, clock.millis() - started);
					trail.add(new Attempt(provider.name(), model, attempt, "ok", 200));
					return new OpenedStream(provider.name(), model, index > 0, retries, List.copyOf(trail), handle, first);
				}
				catch (ProviderBadRequest ex) {
					close(handle);
					record(provider.name(), false, clock.millis() - started);
					retries++;
					trail.add(new Attempt(provider.name(), model, attempt, "bad_request", ex.status()));
					break;
				}
				catch (ProviderTimeout | ProviderRateLimited | ProviderUnavailable ex) {
					close(handle);
					record(provider.name(), false, clock.millis() - started);
					retries++;
					trail.add(new Attempt(provider.name(), model, attempt, resultName(ex), statusOf(ex)));
					if (attempt == retry.maxAttempts()) {
						break;
					}
					pause(delayMillis(retry, attempt, ex));
				}
				catch (java.io.IOException ex) {
					close(handle);
					record(provider.name(), false, clock.millis() - started);
					retries++;
					trail.add(new Attempt(provider.name(), model, attempt, "unavailable", 503));
					if (attempt == retry.maxAttempts()) {
						break;
					}
					pause(delayMillis(retry, attempt, new ProviderUnavailable(provider.name(), "closed")));
				}
			}
		}
		throw new Upstream("All providers failed");
	}

	private static void close(StreamHandle handle) {
		if (handle != null) {
			handle.close();
		}
	}

	public void resetState() {
		samples.clear();
	}

	private boolean allow(String provider) {
		DegradationConfig degradation = requiredConfig().degradation();
		Deque<Sample> recent = recent(provider, degradation.windowSeconds());
		if (recent.size() < 2) {
			return true;
		}
		long failures = recent.stream().filter(sample -> !sample.success()).count();
		double errorRate = (double) failures / recent.size();
		if (errorRate >= degradation.errorRateThreshold()) {
			return false;
		}
		List<Long> latencies = recent.stream().map(Sample::latencyMs).sorted().toList();
		int p95Index = Math.min(latencies.size() - 1, (int) Math.ceil(latencies.size() * 0.95) - 1);
		return latencies.get(Math.max(0, p95Index)) <= degradation.p95LatencyMs();
	}

	private void record(String provider, boolean success, long latencyMs) {
		samples.computeIfAbsent(provider, ignored -> new ArrayDeque<>())
				.addLast(new Sample(clock.instant(), success, Math.max(0, latencyMs)));
	}

	private Deque<Sample> recent(String provider, int windowSeconds) {
		Deque<Sample> deque = samples.computeIfAbsent(provider, ignored -> new ArrayDeque<>());
		Instant cutoff = clock.instant().minus(Duration.ofSeconds(windowSeconds));
		synchronized (deque) {
			while (!deque.isEmpty() && deque.peekFirst().at().isBefore(cutoff)) {
				deque.removeFirst();
			}
			return deque;
		}
	}

	private long delayMillis(RetryConfig retry, int attempt, ProviderCallException error) {
		if (error instanceof ProviderRateLimited limited && limited.retryAfterSeconds() != null
				&& limited.retryAfterSeconds() > 0 && limited.retryAfterSeconds() <= SHORT_RETRY_AFTER_SECONDS) {
			return limited.retryAfterSeconds() * 1000L;
		}
		double delay = retry.initialBackoffMs() * Math.pow(retry.backoffMultiplier(), attempt - 1);
		long millis = Math.max(0, Math.round(delay));
		if (!jitter || millis <= 0) {
			return millis;
		}
		return millis + ThreadLocalRandom.current().nextLong(millis / 5 + 1);
	}

	private void pause(long millis) {
		try {
			sleeper.sleep(millis);
		}
		catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
			throw new Upstream("Retry was interrupted");
		}
	}

	private GatewayConfig requiredConfig() {
		GatewayConfig config = seeder.gatewayConfig();
		if (config == null) {
			throw new IllegalStateException("Gateway config is not loaded");
		}
		return config;
	}

	private static String resultName(ProviderCallException error) {
		if (error instanceof ProviderTimeout) {
			return "timeout";
		}
		if (error instanceof ProviderRateLimited) {
			return "rate_limited";
		}
		return "unavailable";
	}

	private static Integer statusOf(ProviderCallException error) {
		if (error instanceof ProviderRateLimited) {
			return 429;
		}
		if (error instanceof ProviderUnavailable) {
			return 503;
		}
		return null;
	}

	public record Attempt(String provider, String model, int attempt, String result, Integer status) {
	}

	public record DispatchResult(String provider, String model, boolean fallback, int retries, List<Attempt> trail,
			ChatResponse response) {
	}

	public record OpenedStream(String provider, String model, boolean fallback, int retries, List<Attempt> trail,
			StreamHandle handle, byte[] firstFrame) {
	}

	private record Sample(Instant at, boolean success, long latencyMs) {
	}

	@FunctionalInterface
	interface Sleeper {
		void sleep(long millis) throws InterruptedException;
	}

}

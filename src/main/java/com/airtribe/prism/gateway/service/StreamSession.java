package com.airtribe.prism.gateway.service;

import com.airtribe.prism.gateway.cache.CacheHit;
import com.airtribe.prism.gateway.cache.CacheScope;
import com.airtribe.prism.gateway.dispatch.Dispatcher.OpenedStream;
import com.airtribe.prism.gateway.limits.LimitsService.Tenant;

import tools.jackson.databind.JsonNode;

public final class StreamSession {

	private final CompletionTrace trace;

	private final Tenant tenant;

	private final JsonNode body;

	private final CacheScope scope;

	private final boolean cacheable;

	private final boolean includeUsage;

	private final boolean cacheHit;

	private final CacheHit hit;

	private final OpenedStream opened;

	private final long startedNanos;

	StreamSession(CompletionTrace trace, Tenant tenant, JsonNode body, CacheScope scope, boolean cacheable,
			boolean includeUsage, boolean cacheHit, CacheHit hit, OpenedStream opened, long startedNanos) {
		this.trace = trace;
		this.tenant = tenant;
		this.body = body;
		this.scope = scope;
		this.cacheable = cacheable;
		this.includeUsage = includeUsage;
		this.cacheHit = cacheHit;
		this.hit = hit;
		this.opened = opened;
		this.startedNanos = startedNanos;
	}

	CompletionTrace trace() {
		return trace;
	}

	Tenant tenant() {
		return tenant;
	}

	JsonNode body() {
		return body;
	}

	CacheScope scope() {
		return scope;
	}

	boolean cacheable() {
		return cacheable;
	}

	boolean includeUsage() {
		return includeUsage;
	}

	boolean cacheHit() {
		return cacheHit;
	}

	CacheHit hit() {
		return hit;
	}

	OpenedStream opened() {
		return opened;
	}

	long startedNanos() {
		return startedNanos;
	}

}

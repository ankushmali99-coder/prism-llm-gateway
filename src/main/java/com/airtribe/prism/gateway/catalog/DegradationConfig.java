package com.airtribe.prism.gateway.catalog;

public record DegradationConfig(double errorRateThreshold, int windowSeconds, int p95LatencyMs) {
}

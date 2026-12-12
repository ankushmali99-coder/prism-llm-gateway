package com.airtribe.prism.gateway.catalog;

public record RetryConfig(int maxAttempts, int initialBackoffMs, double backoffMultiplier) {
}

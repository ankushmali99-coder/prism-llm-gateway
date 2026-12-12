package com.airtribe.prism.gateway.service;

import java.math.BigDecimal;

public final class CompletionTrace {

	public static final String ATTRIBUTE = "prism.completion";

	public String virtualKey;

	public String requestedModel;

	public String resolvedModel;

	public String provider;

	public Integer statusCode;

	public String outcome;

	public Long promptTokens;

	public Long completionTokens;

	public BigDecimal cost;

	public String cacheResult = "miss";

	public boolean fallback;

	public int retries;

	public String attemptTrail;

	public String routedTier;

	public String routedReason;

	public Integer latencyMs;

	public String errorCode;

	public boolean reserved;

	public boolean settled;

	public BigDecimal reservation = BigDecimal.ZERO;

	/** The stream body finishes the log and the reservation after the controller returns. */
	public boolean deferLog;

}

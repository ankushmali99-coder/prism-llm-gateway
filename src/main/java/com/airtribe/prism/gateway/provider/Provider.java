package com.airtribe.prism.gateway.provider;

public interface Provider {

	String name();

	ChatResponse chat(ChatRequest request);

	StreamHandle openStream(ChatRequest request);

	boolean healthy();

}

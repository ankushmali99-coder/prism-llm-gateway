package com.airtribe.prism.gateway.cache;

public interface Embedder {

	String name();

	/** Unit-length vector. Callers compare with a dot product. */
	float[] embed(String text);

}

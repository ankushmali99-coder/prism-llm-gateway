package com.airtribe.prism.gateway.provider;

public interface StreamHandle extends AutoCloseable {

	int read(byte[] buffer, int offset, int length) throws java.io.IOException;

	@Override
	void close();

}

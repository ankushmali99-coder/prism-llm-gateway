package com.airtribe.prism.gateway.filter;

import java.io.IOException;

import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import com.airtribe.prism.gateway.config.GatewayProperties;
import com.airtribe.prism.gateway.exception.ErrorResponses;
import com.airtribe.prism.gateway.exception.GatewayException;
import com.airtribe.prism.gateway.util.PrismHeaders;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;

@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 1)
public class RequestSizeFilter extends OncePerRequestFilter {

	private final GatewayProperties properties;

	public RequestSizeFilter(GatewayProperties properties) {
		this.properties = properties;
	}

	@Override
	protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
			throws ServletException, IOException {
		String method = request.getMethod();
		if (!isStateChanging(method)) {
			filterChain.doFilter(request, response);
			return;
		}
		int max = properties.getMaxRequestBytes();
		long length = request.getContentLengthLong();
		if (length > max) {
			if (PrismHeaders.isUnifiedChat(request)) {
				PrismHeaders.writeDefault(response);
			}
			ErrorResponses.write(response, HttpServletResponse.SC_REQUEST_ENTITY_TOO_LARGE, "payload_too_large",
					"Request body exceeds the configured limit");
			return;
		}
		filterChain.doFilter(new LimitedRequest(request, max), response);
	}

	private static boolean isStateChanging(String method) {
		return "POST".equalsIgnoreCase(method) || "PUT".equalsIgnoreCase(method) || "PATCH".equalsIgnoreCase(method)
				|| "DELETE".equalsIgnoreCase(method);
	}

	private static final class LimitedRequest extends HttpServletRequestWrapper {

		private final int max;

		private LimitedRequest(HttpServletRequest request, int max) {
			super(request);
			this.max = max;
		}

		@Override
		public ServletInputStream getInputStream() throws IOException {
			return new LimitedStream(super.getInputStream(), max);
		}

	}

	private static final class LimitedStream extends ServletInputStream {

		private final ServletInputStream delegate;

		private final int max;

		private int read;

		private LimitedStream(ServletInputStream delegate, int max) {
			this.delegate = delegate;
			this.max = max;
		}

		@Override
		public int read() throws IOException {
			int value = delegate.read();
			if (value >= 0) {
				count(1);
			}
			return value;
		}

		@Override
		public int read(byte[] buffer, int offset, int length) throws IOException {
			int count = delegate.read(buffer, offset, length);
			if (count > 0) {
				count(count);
			}
			return count;
		}

		private void count(int count) {
			read += count;
			if (read > max) {
				throw new GatewayException(413, "payload_too_large", "Request body exceeds the configured limit");
			}
		}

		@Override
		public boolean isFinished() {
			return delegate.isFinished();
		}

		@Override
		public boolean isReady() {
			return delegate.isReady();
		}

		@Override
		public void setReadListener(ReadListener readListener) {
			delegate.setReadListener(readListener);
		}

	}

}

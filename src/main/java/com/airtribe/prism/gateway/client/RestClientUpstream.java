package com.airtribe.prism.gateway.client;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import com.airtribe.prism.gateway.config.GatewayProperties;
import com.airtribe.prism.gateway.dto.UpstreamResponse;
import com.airtribe.prism.gateway.exception.GatewayException;

import tools.jackson.databind.JsonNode;

public class RestClientUpstream implements UpstreamTransport {

	static final int MAX_RESPONSE_BYTES = 2 * 1024 * 1024;

	private static final Logger log = LoggerFactory.getLogger(RestClientUpstream.class);

	private final RestClient restClient;

	public RestClientUpstream(RestClient.Builder builder, GatewayProperties properties) {
		Duration timeout = properties.getRequestTimeout();
		HttpClient httpClient = HttpClient.newBuilder().connectTimeout(properties.getConnectTimeout()).build();
		JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(httpClient);
		requestFactory.setReadTimeout(timeout);
		this.restClient = builder.requestFactory(requestFactory).build();
	}

	@Override
	public UpstreamResponse postJson(URI uri, String apiKey, JsonNode body) {
		try {
			RestClient.RequestBodySpec spec = restClient.post()
				.uri(uri)
				.contentType(MediaType.APPLICATION_JSON);
			if (apiKey != null && !apiKey.isBlank()) {
				spec = spec.header(HttpHeaders.AUTHORIZATION, "Bearer " + apiKey);
			}
			return spec.body(body).exchange((request, response) -> {
				byte[] payload;
				try (InputStream input = response.getBody()) {
					payload = readLimited(input);
				}
				return new UpstreamResponse(response.getStatusCode().value(), payload);
			});
		}
		catch (GatewayException exception) {
			throw exception;
		}
		catch (RestClientException exception) {
			GatewayException gateway = findGateway(exception);
			if (gateway != null) {
				throw gateway;
			}
			log.warn("Upstream call to host {} failed ({})", uri.getHost(), exception.getClass().getSimpleName());
			throw new GatewayException(502, "upstream_unreachable", "Could not reach the upstream provider");
		}
	}

	private static byte[] readLimited(InputStream input) throws IOException {
		ByteArrayOutputStream output = new ByteArrayOutputStream();
		byte[] buffer = new byte[8192];
		int total = 0;
		int read;
		while ((read = input.read(buffer)) != -1) {
			total += read;
			if (total > MAX_RESPONSE_BYTES) {
				throw new GatewayException(502, "upstream_too_large", "Upstream response exceeded 2 MiB");
			}
			output.write(buffer, 0, read);
		}
		return output.toByteArray();
	}

	private static GatewayException findGateway(Throwable throwable) {
		Throwable current = throwable;
		while (current != null) {
			if (current instanceof GatewayException gateway) {
				return gateway;
			}
			current = current.getCause();
		}
		return null;
	}

}

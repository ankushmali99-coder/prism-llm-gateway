package com.airtribe.prism.gateway.client;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Test;
import org.springframework.web.client.RestClient;

import com.airtribe.prism.gateway.config.GatewayProperties;
import com.airtribe.prism.gateway.dto.UpstreamResponse;
import com.airtribe.prism.gateway.exception.GatewayException;
import com.sun.net.httpserver.HttpServer;

import tools.jackson.databind.json.JsonMapper;

class RestClientUpstreamTest {

	private final JsonMapper mapper = JsonMapper.builder().build();

	@Test
	void postsJsonAndBearerToken() throws Exception {
		AtomicReference<String> method = new AtomicReference<>();
		AtomicReference<String> authorization = new AtomicReference<>();
		AtomicReference<String> body = new AtomicReference<>();
		HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		server.createContext("/v1/chat/completions", exchange -> {
			method.set(exchange.getRequestMethod());
			authorization.set(exchange.getRequestHeaders().getFirst("Authorization"));
			body.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
			byte[] response = "{\"id\":\"from-upstream\"}".getBytes(StandardCharsets.UTF_8);
			exchange.getResponseHeaders().add("Content-Type", "application/json");
			exchange.sendResponseHeaders(201, response.length);
			exchange.getResponseBody().write(response);
			exchange.close();
		});
		server.start();
		try {
			RestClientUpstream upstream = new RestClientUpstream(RestClient.builder(), properties(Duration.ofSeconds(5)));
			int port = server.getAddress().getPort();
			UpstreamResponse response = upstream.postJson(URI.create("http://127.0.0.1:" + port + "/v1/chat/completions"),
					"test-key", mapper.readTree("{\"model\":\"m\"}"));
			assertThat(response.status()).isEqualTo(201);
			assertThat(new String(response.body(), StandardCharsets.UTF_8)).contains("from-upstream");
			assertThat(method.get()).isEqualTo("POST");
			assertThat(authorization.get()).isEqualTo("Bearer test-key");
			assertThat(body.get()).contains("\"model\":\"m\"");
		}
		finally {
			server.stop(0);
		}
	}

	@Test
	void connectionRefusedBecomesUpstreamUnreachable() throws Exception {
		int port;
		try (ServerSocket socket = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
			port = socket.getLocalPort();
		}
		RestClientUpstream upstream = new RestClientUpstream(RestClient.builder(), properties(Duration.ofSeconds(2)));
		assertThatThrownBy(() -> upstream.postJson(URI.create("http://127.0.0.1:" + port + "/v1/chat/completions"),
				"test-key", mapper.readTree("{\"model\":\"m\"}")))
			.isInstanceOf(GatewayException.class)
			.satisfies(error -> {
				GatewayException gateway = (GatewayException) error;
				assertThat(gateway.getStatus()).isEqualTo(502);
				assertThat(gateway.getCode()).isEqualTo("upstream_unreachable");
				assertThat(gateway.getMessage()).doesNotContain("test-key");
			});
	}

	private static GatewayProperties properties(Duration timeout) {
		GatewayProperties properties = new GatewayProperties();
		properties.setRequestTimeout(timeout);
		return properties;
	}

}

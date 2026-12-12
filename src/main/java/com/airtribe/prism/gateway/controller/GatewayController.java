package com.airtribe.prism.gateway.controller;

import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

import com.airtribe.prism.gateway.service.ChatCompletionService;
import com.airtribe.prism.gateway.service.GatewayService;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import tools.jackson.databind.JsonNode;

/**
 * HTTP entry points. {@code /api/v1} is the older chat API: the caller names a provider, streaming is
 * rejected, and repeats are an in-memory exact match. {@code POST /v1/chat/completions} is the Prism
 * data plane (virtual keys, routing, semantic cache, budgets, and SSE).
 */
@RestController
public class GatewayController {

	private final GatewayService gatewayService;

	private final ChatCompletionService chatCompletions;

	public GatewayController(GatewayService gatewayService, ChatCompletionService chatCompletions) {
		this.gatewayService = gatewayService;
		this.chatCompletions = chatCompletions;
	}

	/** Providers for the older API: id, base URL, and a {@code configured} flag. The API key is omitted. */
	@GetMapping(path = { "/", "/api/v1/status" }, produces = MediaType.APPLICATION_JSON_VALUE)
	public JsonNode status() {
		return gatewayService.status();
	}

	/** Older completion path. A body with {@code stream: true} is rejected before any provider call. */
	@PostMapping(path = "/api/v1/chat/completions", consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
	public ResponseEntity<JsonNode> chat(@RequestBody JsonNode body) {
		return gatewayService.complete(body);
	}

	/**
	 * Prism chat completion. {@code complete()} finishes authentication, the allowlist, the rate limit,
	 * routing, the cache lookup, and the budget reservation before this method writes a byte. For a
	 * stream it also reads the first upstream SSE event, which is the only window where retries and
	 * failover can still switch providers.
	 */
	@PostMapping(path = "/v1/chat/completions", consumes = MediaType.APPLICATION_JSON_VALUE)
	public ResponseEntity<?> chatCompletions(
			@RequestHeader(value = "Authorization", required = false) String authorization, @RequestBody JsonNode body,
			HttpServletRequest request, HttpServletResponse response) throws java.io.IOException {
		ChatCompletionService.Prepared prepared = chatCompletions.complete(authorization, body, request);
		if (prepared instanceof ChatCompletionService.Events events) {
			/*
			 * Spring MVC 7.1 treats StreamingResponseBody as a return value only when the method is
			 * declared to return StreamingResponseBody or ResponseEntity<StreamingResponseBody>. This
			 * method returns ResponseEntity<?> so a JSON completion can share it, and a returned stream
			 * would be encoded as a normal body (HttpMessageNotWritableException). Write the SSE body
			 * on this thread and return null. Buffer size 1 keeps Tomcat from holding lines back; the
			 * flush pushes the last line. writeStream settles the reservation and inserts the log row
			 * after the body, so a logging failure cannot turn a finished stream into an error response.
			 */
			response.setStatus(HttpServletResponse.SC_OK);
			response.setBufferSize(1);
			response.setContentType(MediaType.TEXT_EVENT_STREAM_VALUE);
			events.headers().forEach((name, values) -> values.forEach(value -> response.addHeader(name, value)));
			StreamingResponseBody stream = output -> chatCompletions.writeStream(events.session(), output);
			stream.writeTo(response.getOutputStream());
			response.flushBuffer();
			return null;
		}
		ChatCompletionService.Completed completed = ((ChatCompletionService.Json) prepared).completed();
		return ResponseEntity.ok().headers(completed.headers()).contentType(MediaType.APPLICATION_JSON)
				.body(completed.body());
	}

}

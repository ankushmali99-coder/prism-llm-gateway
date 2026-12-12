package com.airtribe.prism.gateway.exception;

import java.util.Map;

import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import com.airtribe.prism.gateway.error.PrismException;
import com.airtribe.prism.gateway.error.RateLimit;
import com.airtribe.prism.gateway.money.CostFormatter;
import com.airtribe.prism.gateway.money.TokenCost;
import com.airtribe.prism.gateway.service.CompletionTrace;
import com.airtribe.prism.gateway.service.RequestLogStore;
import com.airtribe.prism.gateway.util.PrismHeaders;

import jakarta.servlet.http.HttpServletRequest;

@RestControllerAdvice
public class GatewayExceptionHandler {

	private final RequestLogStore requestLogs;

	public GatewayExceptionHandler(RequestLogStore requestLogs) {
		this.requestLogs = requestLogs;
	}

	@ExceptionHandler(PrismException.class)
	public ResponseEntity<Map<String, Object>> handlePrism(PrismException exception, HttpServletRequest request) {
		CompletionTrace trace = (CompletionTrace) request.getAttribute(CompletionTrace.ATTRIBUTE);
		String provider = trace == null || trace.provider == null ? "none" : trace.provider;
		boolean fallback = trace != null && trace.fallback;
		String cost = CostFormatter.format(trace == null ? null : trace.cost);
		HttpHeaders headers = new HttpHeaders();
		PrismHeaders.apply(headers, provider, "miss", fallback, cost);
		if (exception instanceof RateLimit rateLimit) {
			headers.set(HttpHeaders.RETRY_AFTER, Integer.toString(rateLimit.retryAfterSeconds()));
		}
		return ResponseEntity.status(exception.status()).headers(headers).contentType(MediaType.APPLICATION_JSON)
				.body(errorBody(exception.getMessage(), exception.type(), exception.code()));
	}

	@ExceptionHandler(GatewayException.class)
	public ResponseEntity<Map<String, Object>> handleGateway(GatewayException exception, HttpServletRequest request) {
		if (PrismHeaders.isUnifiedChat(request)) {
			return unified(exception.getStatus(), exception.getCode(), exception.getCode(), exception.getMessage());
		}
		return error(exception.getStatus(), exception.getCode(), exception.getMessage());
	}

	@ExceptionHandler(HttpMessageNotReadableException.class)
	public ResponseEntity<Map<String, Object>> handleUnreadable(HttpMessageNotReadableException exception,
			HttpServletRequest request) {
		GatewayException gateway = findGateway(exception);
		if (gateway != null) {
			return handleGateway(gateway, request);
		}
		if (PrismHeaders.isUnifiedChat(request)) {
			CompletionTrace trace = new CompletionTrace();
			trace.virtualKey = RequestLogStore.truncateKey(com.airtribe.prism.gateway.limits.LimitsService.bearerToken(
					request.getHeader(HttpHeaders.AUTHORIZATION)));
			trace.statusCode = HttpStatus.BAD_REQUEST.value();
			trace.outcome = "rejected_request";
			trace.errorCode = "invalid_request_error";
			trace.cost = TokenCost.zero();
			trace.cacheResult = "miss";
			requestLogs.insert(trace);
			return unified(HttpStatus.BAD_REQUEST.value(), "invalid_request_error", "invalid_request_error",
					"Request body must be valid JSON");
		}
		return error(HttpStatus.BAD_REQUEST.value(), "invalid_json", "Request body must be valid JSON");
	}

	private static ResponseEntity<Map<String, Object>> error(int status, String code, String message) {
		return ResponseEntity.status(status).contentType(MediaType.APPLICATION_JSON).body(ErrorResponses.body(code, message));
	}

	private static ResponseEntity<Map<String, Object>> unified(int status, String type, String code, String message) {
		HttpHeaders headers = new HttpHeaders();
		PrismHeaders.apply(headers, "none", "miss", false, CostFormatter.format(null));
		return ResponseEntity.status(status).headers(headers).contentType(MediaType.APPLICATION_JSON)
				.body(errorBody(message, type, code));
	}

	private static Map<String, Object> errorBody(String message, String type, String code) {
		return Map.of("error", Map.of("message", message, "type", type, "code", code));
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

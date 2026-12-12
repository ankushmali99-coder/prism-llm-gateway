package com.airtribe.prism.gateway.controller;

import java.util.Map;

import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.airtribe.prism.gateway.admin.AdminErrors;
import com.airtribe.prism.gateway.admin.AdminFailure;
import com.airtribe.prism.gateway.admin.AdminReadService;

@RestController
@RequestMapping("/admin")
public class AdminController {

	private final AdminReadService admin;

	public AdminController(AdminReadService admin) {
		this.admin = admin;
	}

	@GetMapping(path = "/usage", produces = MediaType.APPLICATION_JSON_VALUE)
	public Map<String, Object> usage(@RequestParam(name = "key", required = false) String key,
			@RequestParam(name = "from", required = false) String from, @RequestParam(name = "to", required = false) String to) {
		return admin.usage(key, from, to);
	}

	@GetMapping(path = "/logs", produces = MediaType.APPLICATION_JSON_VALUE)
	public Map<String, Object> logs(@RequestParam(name = "key", required = false) String key,
			@RequestParam(name = "limit", required = false) String limit) {
		return admin.logs(key, limit);
	}

	@GetMapping(path = "/cache/stats", produces = MediaType.APPLICATION_JSON_VALUE)
	public Map<String, Object> cacheStats(@RequestParam(name = "key", required = false) String key) {
		return admin.cacheStats(key);
	}

	@ExceptionHandler(AdminFailure.class)
	public ResponseEntity<Map<String, Object>> failure(AdminFailure failure) {
		return ResponseEntity.status(failure.status()).contentType(MediaType.APPLICATION_JSON)
				.body(AdminErrors.body(failure.getMessage(), failure.type(), failure.code()));
	}

}

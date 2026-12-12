package com.airtribe.prism.gateway.controller;

import java.util.Map;

import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class HealthController {

	private final JdbcTemplate jdbc;

	public HealthController(JdbcTemplate jdbc) {
		this.jdbc = jdbc;
	}

	@GetMapping("/health")
	public ResponseEntity<Map<String, String>> health() {
		try {
			Integer one = jdbc.queryForObject("SELECT 1", Integer.class);
			if (one != null && one == 1) {
				return ResponseEntity.ok(Map.of("status", "ok"));
			}
		}
		catch (RuntimeException ignored) {
			// Database details stay off the response.
		}
		return ResponseEntity.status(503).body(Map.of("status", "down"));
	}

}

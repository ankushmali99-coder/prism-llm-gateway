package com.airtribe.prism.gateway.controller;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

import org.springframework.core.io.ClassPathResource;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class OpsController {

	private static final MediaType HTML = new MediaType(MediaType.TEXT_HTML, StandardCharsets.UTF_8);

	@GetMapping(path = "/ops", produces = "text/html")
	public ResponseEntity<byte[]> ops() throws IOException {
		ClassPathResource page = new ClassPathResource("static/ops.html");
		return ResponseEntity.ok().contentType(HTML).body(page.getContentAsByteArray());
	}

}

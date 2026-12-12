package com.airtribe.prism.gateway.filter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import com.airtribe.prism.gateway.admin.AdminAuth;
import com.airtribe.prism.gateway.config.PrismSettings;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 20)
public class AdminAuthFilter extends OncePerRequestFilter {

	private static final String UNAUTHORIZED = """
			{"error":{"message":"Invalid API key.","type":"authentication_error","code":"authentication_error"}}""";

	private final PrismSettings settings;

	public AdminAuthFilter(PrismSettings settings) {
		this.settings = settings;
	}

	@Override
	protected boolean shouldNotFilter(HttpServletRequest request) {
		return !isAdmin(request.getRequestURI());
	}

	@Override
	protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
			throws ServletException, IOException {
		if (!AdminAuth.allowed(settings.getAdminKey(), request.getHeader("Authorization"))) {
			response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
			response.setCharacterEncoding(StandardCharsets.UTF_8.name());
			response.setContentType(MediaType.APPLICATION_JSON_VALUE);
			response.getWriter().write(UNAUTHORIZED);
			return;
		}
		filterChain.doFilter(request, response);
	}

	static boolean isAdmin(String path) {
		return "/admin".equals(path) || (path != null && path.startsWith("/admin/"));
	}

}

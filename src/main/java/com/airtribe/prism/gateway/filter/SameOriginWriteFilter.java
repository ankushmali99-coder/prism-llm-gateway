package com.airtribe.prism.gateway.filter;

import java.io.IOException;

import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import com.airtribe.prism.gateway.exception.ErrorResponses;
import com.airtribe.prism.gateway.util.PrismHeaders;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class SameOriginWriteFilter extends OncePerRequestFilter {

	@Override
	protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
			throws ServletException, IOException {
		if (!isStateChanging(request.getMethod())) {
			filterChain.doFilter(request, response);
			return;
		}
		String site = request.getHeader("Sec-Fetch-Site");
		if (site == null || site.isBlank() || "same-origin".equalsIgnoreCase(site.trim())
				|| "none".equalsIgnoreCase(site.trim())) {
			filterChain.doFilter(request, response);
			return;
		}
		if (PrismHeaders.isUnifiedChat(request)) {
			PrismHeaders.writeDefault(response);
		}
		ErrorResponses.write(response, HttpServletResponse.SC_FORBIDDEN, "cross_site_refused",
				"Cross-site write refused");
	}

	private static boolean isStateChanging(String method) {
		return "POST".equalsIgnoreCase(method) || "PUT".equalsIgnoreCase(method) || "PATCH".equalsIgnoreCase(method)
				|| "DELETE".equalsIgnoreCase(method);
	}

}

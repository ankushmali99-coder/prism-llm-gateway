package com.airtribe.prism.gateway.util;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;

import org.junit.jupiter.api.Test;

class RequestCostTest {

	@Test
	void pricesUsagePerMillionTokens() {
		BigDecimal cost = RequestCost.of(5, 17, new BigDecimal("0.15"), new BigDecimal("0.60"));
		assertThat(RequestCost.formatUsd(cost)).isEqualTo("0.00001095");
	}

	@Test
	void zeroUsageAndCacheHitsFormatAsZero() {
		assertThat(RequestCost.formatUsd(RequestCost.of(0, 0, new BigDecimal("3.00"), new BigDecimal("15.00"))))
			.isEqualTo("0");
		assertThat(RequestCost.formatUsd(BigDecimal.ZERO)).isEqualTo("0");
		assertThat(RequestCost.formatUsd(null)).isEqualTo("0");
	}

}

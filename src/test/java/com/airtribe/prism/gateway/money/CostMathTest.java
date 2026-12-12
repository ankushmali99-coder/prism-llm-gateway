package com.airtribe.prism.gateway.money;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;

import org.junit.jupiter.api.Test;

class CostMathTest {

	private static final BigDecimal INPUT = new BigDecimal("0.15");

	private static final BigDecimal OUTPUT = new BigDecimal("0.60");

	@Test
	void inputAndOutputRatesAreChargedSeparately() {
		assertThat(TokenCost.of(1_000_000, 0, INPUT, OUTPUT)).isEqualByComparingTo("0.15000000");
		assertThat(TokenCost.of(0, 1_000_000, INPUT, OUTPUT)).isEqualByComparingTo("0.60000000");
		assertThat(TokenCost.of(1_000_000, 1_000_000, INPUT, OUTPUT)).isEqualByComparingTo("0.75000000");
	}

	@Test
	void costScalesLinearlyWithTokens() {
		BigDecimal once = TokenCost.of(10, 20, INPUT, OUTPUT);
		BigDecimal twice = TokenCost.of(20, 40, INPUT, OUTPUT);
		assertThat(twice).isEqualByComparingTo(once.multiply(BigDecimal.valueOf(2)));
	}

	@Test
	void zeroTokensAndNegativeTokensAreZero() {
		assertThat(TokenCost.of(0, 0, INPUT, OUTPUT)).isEqualByComparingTo("0.00000000");
		assertThat(TokenCost.of(-4, -8, INPUT, OUTPUT)).isEqualByComparingTo("0.00000000");
		assertThat(CostFormatter.format(TokenCost.zero())).isEqualTo("0.00000000");
		assertThat(CostFormatter.format(null)).isEqualTo("0.00000000");
	}

	@Test
	void headerFormatNeverUsesScientificNotation() {
		String small = CostFormatter.format(TokenCost.of(1, 1, INPUT, OUTPUT));
		String large = CostFormatter.format(TokenCost.of(2_000_000, 4_000_000, new BigDecimal("3.00"), new BigDecimal("15.00")));
		assertThat(small).isEqualTo("0.00000075");
		assertThat(large).isEqualTo("66.00000000");
		assertThat(small).doesNotContain("E").doesNotContain("e");
		assertThat(large).doesNotContain("E").doesNotContain("e");
	}

}

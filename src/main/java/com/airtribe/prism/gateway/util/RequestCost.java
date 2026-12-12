package com.airtribe.prism.gateway.util;

import java.math.BigDecimal;
import java.math.RoundingMode;

public final class RequestCost {

	private static final BigDecimal MILLION = new BigDecimal("1000000");

	private RequestCost() {
	}

	public static BigDecimal of(int promptTokens, int completionTokens, BigDecimal inputPer1m, BigDecimal outputPer1m) {
		int prompt = Math.max(promptTokens, 0);
		int completion = Math.max(completionTokens, 0);
		BigDecimal input = nonNegative(inputPer1m);
		BigDecimal output = nonNegative(outputPer1m);
		return input.multiply(BigDecimal.valueOf(prompt))
			.add(output.multiply(BigDecimal.valueOf(completion)))
			.divide(MILLION, 12, RoundingMode.HALF_UP);
	}

	public static String formatUsd(BigDecimal cost) {
		if (cost == null || cost.signum() == 0) {
			return "0";
		}
		return cost.stripTrailingZeros().toPlainString();
	}

	private static BigDecimal nonNegative(BigDecimal value) {
		if (value == null || value.signum() < 0) {
			return BigDecimal.ZERO;
		}
		return value;
	}

}

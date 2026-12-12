package com.airtribe.prism.gateway.money;

import java.math.BigDecimal;
import java.math.RoundingMode;

public final class TokenCost {

	public static final int SCALE = 8;

	private static final BigDecimal MILLION = BigDecimal.valueOf(1_000_000L);

	private TokenCost() {
	}

	public static BigDecimal zero() {
		return BigDecimal.ZERO.setScale(SCALE, RoundingMode.HALF_UP);
	}

	public static BigDecimal of(long promptTokens, long completionTokens, BigDecimal inputPer1m, BigDecimal outputPer1m) {
		BigDecimal input = inputPer1m == null ? BigDecimal.ZERO : inputPer1m;
		BigDecimal output = outputPer1m == null ? BigDecimal.ZERO : outputPer1m;
		return BigDecimal.valueOf(Math.max(0, promptTokens)).multiply(input)
				.add(BigDecimal.valueOf(Math.max(0, completionTokens)).multiply(output))
				.divide(MILLION, SCALE, RoundingMode.HALF_UP);
	}

}

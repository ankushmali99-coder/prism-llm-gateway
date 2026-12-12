package com.airtribe.prism.gateway.money;

import java.math.BigDecimal;
import java.math.RoundingMode;

public final class CostFormatter {

	private CostFormatter() {
	}

	public static String format(BigDecimal value) {
		BigDecimal scaled = value == null ? TokenCost.zero() : value.setScale(TokenCost.SCALE, RoundingMode.HALF_UP);
		return scaled.toPlainString();
	}

}

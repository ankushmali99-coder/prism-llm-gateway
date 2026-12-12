package com.airtribe.prism.gateway.error;

import java.math.BigDecimal;

public final class BudgetExceeded extends PrismException {

	public BudgetExceeded(BigDecimal monthlyBudgetUsd) {
		super("Monthly budget of $" + monthlyBudgetUsd.stripTrailingZeros().toPlainString() + " exhausted for this key");
	}

	@Override
	public int status() {
		return 402;
	}

	@Override
	public String type() {
		return "budget_exceeded";
	}

	@Override
	public String code() {
		return "budget_exceeded";
	}

}

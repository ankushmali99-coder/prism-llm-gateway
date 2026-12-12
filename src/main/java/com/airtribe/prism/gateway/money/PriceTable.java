package com.airtribe.prism.gateway.money;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.Map;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

@Component
public class PriceTable {

	private final JdbcTemplate jdbc;

	private volatile Map<String, Rate> rates = Map.of();

	public PriceTable(JdbcTemplate jdbc) {
		this.jdbc = jdbc;
	}

	public BigDecimal costUsd(String model, long promptTokens, long completionTokens) {
		Rate rate = rates().get(model);
		if (rate == null) {
			return TokenCost.zero();
		}
		return TokenCost.of(promptTokens, completionTokens, rate.inputPer1m(), rate.outputPer1m());
	}

	private Map<String, Rate> rates() {
		Map<String, Rate> current = rates;
		if (!current.isEmpty()) {
			return current;
		}
		synchronized (this) {
			if (!rates.isEmpty()) {
				return rates;
			}
			Map<String, Rate> loaded = new HashMap<>();
			jdbc.query("SELECT model, input_per_1m, output_per_1m FROM model_prices", rs -> {
				loaded.put(rs.getString("model"), new Rate(rs.getBigDecimal("input_per_1m"), rs.getBigDecimal("output_per_1m")));
			});
			rates = Map.copyOf(loaded);
			return rates;
		}
	}

	private record Rate(BigDecimal inputPer1m, BigDecimal outputPer1m) {
	}

}

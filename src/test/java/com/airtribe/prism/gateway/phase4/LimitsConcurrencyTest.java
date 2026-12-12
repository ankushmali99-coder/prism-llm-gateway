package com.airtribe.prism.gateway.phase4;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.sql.PreparedStatement;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

import com.airtribe.prism.gateway.error.BudgetExceeded;
import com.airtribe.prism.gateway.error.RateLimit;
import com.airtribe.prism.gateway.limits.LimitsService;
import com.airtribe.prism.gateway.limits.LimitsService.Tenant;
import com.airtribe.prism.gateway.money.TokenCost;

@SpringBootTest
class LimitsConcurrencyTest {

	private static final String RPM_KEY = "prism-sk-phase4-rpm";

	private static final String USAGE_KEY = "prism-sk-phase4-usage";

	private static final String BUDGET_KEY = "prism-sk-phase4-budget";

	private static final String PRUNE_KEY = "prism-sk-phase4-prune";

	@Autowired
	private LimitsService limits;

	@Autowired
	private JdbcTemplate jdbc;

	@BeforeEach
	void clean() {
		jdbc.update("DELETE FROM request_logs");
		jdbc.update("DELETE FROM rate_limit_windows");
		jdbc.update("DELETE FROM usage_periods");
		jdbc.update("DELETE FROM cache_entries");
		insertKey(RPM_KEY, new BigDecimal("50.00000000"), 10);
		insertKey(USAGE_KEY, new BigDecimal("50.00000000"), 1000);
		insertKey(BUDGET_KEY, new BigDecimal("1.00000000"), 1000);
		insertKey(PRUNE_KEY, new BigDecimal("50.00000000"), 100);
	}

	@Test
	void fiftyConcurrentRequestsAgainstRpmTenAdmitExactlyTen() throws Exception {
		Tenant tenant = tenant(RPM_KEY, new BigDecimal("50.00000000"), 10);
		int threads = 50;
		CountDownLatch start = new CountDownLatch(1);
		CountDownLatch done = new CountDownLatch(threads);
		AtomicInteger admitted = new AtomicInteger();
		AtomicInteger limited = new AtomicInteger();
		AtomicInteger other = new AtomicInteger();
		ExecutorService pool = Executors.newFixedThreadPool(threads);
		try {
			for (int i = 0; i < threads; i++) {
				pool.submit(() -> {
					await(start);
					try {
						limits.consumeRateLimit(tenant);
						admitted.incrementAndGet();
					}
					catch (RateLimit ex) {
						limited.incrementAndGet();
					}
					catch (RuntimeException ex) {
						other.incrementAndGet();
					}
					finally {
						done.countDown();
					}
				});
			}
			start.countDown();
			assertThat(done.await(30, TimeUnit.SECONDS)).isTrue();
		}
		finally {
			pool.shutdownNow();
		}
		assertThat(other).hasValue(0);
		assertThat(admitted).hasValue(10);
		assertThat(limited).hasValue(40);
		assertThat(jdbc.queryForObject("SELECT count FROM rate_limit_windows WHERE virtual_key = ?", Integer.class, RPM_KEY))
				.isEqualTo(10);
	}

	@Test
	void sixtyConcurrentUsageRecordsSumExactly() throws Exception {
		Tenant tenant = tenant(USAGE_KEY, new BigDecimal("50.00000000"), 1000);
		BigDecimal each = new BigDecimal("0.00000010");
		int threads = 60;
		CountDownLatch start = new CountDownLatch(1);
		CountDownLatch done = new CountDownLatch(threads);
		AtomicInteger failures = new AtomicInteger();
		ExecutorService pool = Executors.newFixedThreadPool(threads);
		try {
			for (int i = 0; i < threads; i++) {
				pool.submit(() -> {
					await(start);
					try {
						limits.settle(tenant, TokenCost.zero(), each, 2, 3, false);
					}
					catch (RuntimeException ex) {
						failures.incrementAndGet();
					}
					finally {
						done.countDown();
					}
				});
			}
			start.countDown();
			assertThat(done.await(30, TimeUnit.SECONDS)).isTrue();
		}
		finally {
			pool.shutdownNow();
		}
		assertThat(failures).hasValue(0);
		assertThat(jdbc.queryForObject("SELECT requests FROM usage_periods WHERE virtual_key = ?", Long.class, USAGE_KEY))
				.isEqualTo(60L);
		assertThat(jdbc.queryForObject("SELECT prompt_tokens FROM usage_periods WHERE virtual_key = ?", Long.class, USAGE_KEY))
				.isEqualTo(120L);
		assertThat(jdbc.queryForObject("SELECT completion_tokens FROM usage_periods WHERE virtual_key = ?", Long.class, USAGE_KEY))
				.isEqualTo(180L);
		assertThat(jdbc.queryForObject("SELECT cost_usd FROM usage_periods WHERE virtual_key = ?", BigDecimal.class, USAGE_KEY))
				.isEqualByComparingTo("0.00000600");
	}

	@Test
	void concurrentReservationsCannotExceedTheBudget() throws Exception {
		Tenant tenant = tenant(BUDGET_KEY, new BigDecimal("1.00000000"), 1000);
		BigDecimal slice = new BigDecimal("0.30000000");
		int threads = 20;
		CountDownLatch start = new CountDownLatch(1);
		CountDownLatch done = new CountDownLatch(threads);
		AtomicInteger reserved = new AtomicInteger();
		AtomicInteger rejected = new AtomicInteger();
		AtomicInteger other = new AtomicInteger();
		ExecutorService pool = Executors.newFixedThreadPool(threads);
		try {
			for (int i = 0; i < threads; i++) {
				pool.submit(() -> {
					await(start);
					try {
						limits.reserveBudget(tenant, slice);
						reserved.incrementAndGet();
					}
					catch (BudgetExceeded ex) {
						rejected.incrementAndGet();
					}
					catch (RuntimeException ex) {
						other.incrementAndGet();
					}
					finally {
						done.countDown();
					}
				});
			}
			start.countDown();
			assertThat(done.await(30, TimeUnit.SECONDS)).isTrue();
		}
		finally {
			pool.shutdownNow();
		}
		assertThat(other).hasValue(0);
		assertThat(reserved).hasValue(3);
		assertThat(rejected).hasValue(17);
		BigDecimal held = jdbc.queryForObject("SELECT reserved_usd FROM usage_periods WHERE virtual_key = ?", BigDecimal.class,
				BUDGET_KEY);
		assertThat(held).isEqualByComparingTo("0.90000000");
		assertThat(held).isLessThanOrEqualTo(new BigDecimal("1.00000000"));
	}

	@Test
	void pruneLeavesTheCurrentWindowUntouched() {
		Tenant tenant = tenant(PRUNE_KEY, new BigDecimal("50.00000000"), 100);
		limits.consumeRateLimit(tenant);
		jdbc.update("INSERT INTO rate_limit_windows (virtual_key, window_start, count) VALUES (?, ?, 9)", PRUNE_KEY,
				Timestamp.from(Instant.now().minus(Duration.ofMinutes(3))));
		int removed = limits.pruneRateLimitWindows();
		assertThat(removed).isEqualTo(1);
		List<Integer> counts = jdbc.queryForList("SELECT count FROM rate_limit_windows WHERE virtual_key = ?", Integer.class,
				PRUNE_KEY);
		assertThat(counts).containsExactly(1);
	}

	private void insertKey(String key, BigDecimal budget, int rpm) {
		jdbc.update(connection -> {
			PreparedStatement statement = connection.prepareStatement("""
					INSERT INTO virtual_keys (
					    virtual_key, team, monthly_budget_usd, requests_per_minute, tokens_per_minute,
					    model_allowlist, cache_enabled, cache_similarity_threshold
					) VALUES (?, 'phase4', ?, ?, 0, ?, false, NULL)
					ON CONFLICT (virtual_key) DO UPDATE SET
					    monthly_budget_usd = EXCLUDED.monthly_budget_usd,
					    requests_per_minute = EXCLUDED.requests_per_minute
					""");
			statement.setString(1, key);
			statement.setBigDecimal(2, budget);
			statement.setInt(3, rpm);
			statement.setArray(4, connection.createArrayOf("text", new String[] { "fast" }));
			return statement;
		});
	}

	private static Tenant tenant(String key, BigDecimal budget, int rpm) {
		return new Tenant(key, budget, rpm, List.of("fast"), "active", false, null);
	}

	private static void await(CountDownLatch latch) {
		try {
			latch.await();
		}
		catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
			throw new IllegalStateException(ex);
		}
	}

}

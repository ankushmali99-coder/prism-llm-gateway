package com.airtribe.prism.gateway.support;

import java.sql.Connection;
import java.sql.Statement;

import org.springframework.context.ApplicationContextInitializer;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.test.context.support.TestPropertySourceUtils;

import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;

public class EmbeddedPostgresInitializer implements ApplicationContextInitializer<ConfigurableApplicationContext> {

	private static EmbeddedPostgres postgres;

	@Override
	public void initialize(ConfigurableApplicationContext context) {
		String override = System.getenv("PRISM_DB_URL");
		if (override != null && !override.isBlank()) {
			return;
		}
		EmbeddedPostgres database = database();
		TestPropertySourceUtils.addInlinedPropertiesToEnvironment(
				context,
				"spring.datasource.url=" + database.getJdbcUrl("postgres", "postgres"),
				"spring.datasource.username=postgres",
				"spring.datasource.password=postgres");
	}

	private static synchronized EmbeddedPostgres database() {
		if (postgres == null) {
			try {
				postgres = EmbeddedPostgres.builder().start();
			}
			catch (Exception ex) {
				throw new IllegalStateException("Could not start embedded Postgres for tests", ex);
			}
		}
		return postgres;
	}

	public static void main(String[] args) throws Exception {
		EmbeddedPostgres database = EmbeddedPostgres.builder().setPort(5432).start();
		try (Connection connection = database.getPostgresDatabase().getConnection();
				Statement statement = connection.createStatement()) {
			statement.execute("CREATE ROLE prism WITH LOGIN PASSWORD 'prism' SUPERUSER");
			statement.execute("CREATE DATABASE prism OWNER prism");
		}
		System.out.println("EMBEDDED_POSTGRES_READY port=" + database.getPort());
		Thread.sleep(Long.MAX_VALUE);
	}

}

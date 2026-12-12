package com.airtribe.prism.gateway.admin;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class AdminAuthTest {

	@Test
	void blankConfiguredKeyRefusesEveryCall() {
		assertThat(AdminAuth.allowed("", "Bearer prism-admin-dev")).isFalse();
		assertThat(AdminAuth.allowed("   ", "Bearer prism-admin-dev")).isFalse();
		assertThat(AdminAuth.allowed(null, "Bearer prism-admin-dev")).isFalse();
	}

	@Test
	void onlyTheConfiguredAdminTokenIsAccepted() {
		assertThat(AdminAuth.allowed("prism-admin-dev", null)).isFalse();
		assertThat(AdminAuth.allowed("prism-admin-dev", "prism-admin-dev")).isFalse();
		assertThat(AdminAuth.allowed("prism-admin-dev", "Bearer prism-sk-free-7g8h9i")).isFalse();
		assertThat(AdminAuth.allowed("prism-admin-dev", "Bearer wrong")).isFalse();
		assertThat(AdminAuth.allowed("prism-admin-dev", "bearer prism-admin-dev")).isTrue();
	}

}

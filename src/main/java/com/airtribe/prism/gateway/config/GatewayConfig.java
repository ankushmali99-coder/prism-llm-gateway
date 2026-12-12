package com.airtribe.prism.gateway.config;

import java.nio.file.Path;
import java.time.Clock;

import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.client.RestClient;

import com.airtribe.prism.gateway.cache.Embedder;
import com.airtribe.prism.gateway.cache.EmbedderFactory;
import com.airtribe.prism.gateway.client.RestClientUpstream;
import com.airtribe.prism.gateway.client.UpstreamTransport;
import com.airtribe.prism.gateway.service.GatewayService;
import com.airtribe.prism.gateway.service.UnifiedChatService;

@Configuration
@EnableConfigurationProperties({ GatewayProperties.class, PrismSettings.class })
public class GatewayConfig {

	@Bean
	TransactionTemplate transactionTemplate(PlatformTransactionManager manager) {
		return new TransactionTemplate(manager);
	}

	@Bean
	Clock clock() {
		return Clock.systemUTC();
	}

	@Bean
	Embedder embedder(PrismSettings settings) {
		return EmbedderFactory.select(Path.of(settings.getEmbedderDir()));
	}

	@Bean
	@ConditionalOnMissingBean(UpstreamTransport.class)
	UpstreamTransport upstreamTransport(GatewayProperties properties) {
		return new RestClientUpstream(RestClient.builder(), properties);
	}

	@Bean
	ApplicationRunner validateGateway(GatewayService gatewayService, UnifiedChatService unifiedChatService) {
		return args -> {
			gatewayService.validateConfiguration();
			unifiedChatService.validateConfiguration();
		};
	}

}

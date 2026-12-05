package com.codeja.master_acdc;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import org.apache.kafka.clients.admin.NewTopic;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.kafka.config.TopicBuilder;

@TestConfiguration(proxyBeanMethods = false)
public class IntegrationTestBeans {
  // Lab S22: ordering.checkout-replies lo declarará el orquestador en producción; hasta entonces
  // solo lo crean los tests, con la configuración de docs/events.md.
  @Bean
  NewTopic checkoutRepliesTopic() {
    return TopicBuilder.name("ordering.checkout-replies")
        .partitions(6)
        .replicas(1)
        .config("retention.ms", "604800000")
        .config("retention.bytes", "-1")
        .config("cleanup.policy", "delete")
        .build();
  }

  @Bean
  @Primary
  Clock checkoutTestClock() {
    return Clock.fixed(Instant.parse("2031-04-01T10:00:00Z"), ZoneOffset.UTC);
  }
}

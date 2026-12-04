package com.codeja.master_acdc.catalog.infrastructure.config;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.util.backoff.BackOffExecution;
import org.springframework.util.backoff.ExponentialBackOff;

class OrderEventsConsumerConfigurationTest {

  @Test
  @DisplayName("Los fallos de infraestructura esperan de forma exponencial sin agotarse")
  void should_wait_exponentially_without_exhaustion_when_infrastructure_fails() {
    ExponentialBackOff backOff = OrderEventsConsumerConfiguration.infrastructureBackOff();

    assertThat(backOff.getInitialInterval()).isEqualTo(500L);
    assertThat(backOff.getMultiplier()).isEqualTo(2.0);
    assertThat(backOff.getMaxInterval()).isEqualTo(30_000L);
    assertThat(backOff.getMaxElapsedTime()).isEqualTo(Long.MAX_VALUE);
    assertThat(backOff.getMaxAttempts()).isEqualTo(Long.MAX_VALUE);

    BackOffExecution execution = backOff.start();
    assertThat(execution.nextBackOff()).isEqualTo(500L);
    assertThat(execution.nextBackOff()).isEqualTo(1_000L);
    assertThat(execution.nextBackOff()).isEqualTo(2_000L);
    assertThat(execution.nextBackOff()).isEqualTo(4_000L);
    assertThat(execution.nextBackOff()).isEqualTo(8_000L);
    assertThat(execution.nextBackOff()).isEqualTo(16_000L);
    assertThat(execution.nextBackOff()).isEqualTo(30_000L);
    assertThat(execution.nextBackOff()).isEqualTo(30_000L);
    assertThat(execution.nextBackOff()).isNotEqualTo(BackOffExecution.STOP);
  }
}

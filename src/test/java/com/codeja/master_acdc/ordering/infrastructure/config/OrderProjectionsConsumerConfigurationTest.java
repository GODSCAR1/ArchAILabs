package com.codeja.master_acdc.ordering.infrastructure.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import com.codeja.master_acdc.ordering.application.OrderProjectionRejectedException;
import com.codeja.master_acdc.ordering.infrastructure.adapters.in.messaging.KafkaConsumerFailureHandling;
import java.util.concurrent.atomic.AtomicInteger;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.kafka.listener.MessageListenerContainer;
import org.springframework.kafka.support.KafkaUtils;

/**
 * Verifica el manejador ensamblado por {@link KafkaConsumerFailureHandling} con un recoverer doble,
 * sin Kafka real, para los tres grupos de proyección que lo comparten.
 */
class OrderProjectionsConsumerConfigurationTest {

  private static final String TOPIC = "ordering.order-events";
  private static final int PARTITION = 0;
  private static final long OFFSET = 42L;

  private final AtomicInteger dltAttempts = new AtomicInteger();
  private final AtomicInteger confirmedRecords = new AtomicInteger();
  private final MessageListenerContainer container = mock(MessageListenerContainer.class);
  private boolean dltAvailable;
  private DefaultErrorHandler handler;

  @BeforeEach
  void setUp() {
    KafkaUtils.setConsumerGroupId("order-summary-projector");
    dltAvailable = true;
    dltAttempts.set(0);
    confirmedRecords.set(0);
    handler =
        KafkaConsumerFailureHandling.errorHandler(
            (record, failure) -> {
              dltAttempts.incrementAndGet();
              if (!dltAvailable) {
                throw new IllegalStateException("DLT down");
              }
              confirmedRecords.incrementAndGet();
            });
  }

  @AfterEach
  void tearDown() {
    KafkaUtils.clearConsumerGroupId();
  }

  @Test
  @DisplayName("DLT de ventas diarias indisponible conserva la inesperada agotada")
  void should_keep_exhausted_unexpected_pending_when_daily_sales_dlt_is_unavailable() {
    KafkaUtils.setConsumerGroupId("daily-sales-projector");
    dltAvailable = false;

    fail(OFFSET, new IllegalStateException("first"));
    fail(OFFSET, new IllegalStateException("second"));
    fail(OFFSET, new IllegalStateException("third"));
    assertThat(fail(OFFSET, new IllegalStateException("fourth"))).isFalse();
    assertThat(dltAttempts).hasValue(1);
    assertThat(confirmedRecords).hasValue(0);

    assertThat(fail(OFFSET, new IllegalStateException("recovery wait"))).isFalse();
    assertThat(dltAttempts).hasValue(1);

    assertThat(fail(OFFSET, new IllegalStateException("retry DLT"))).isFalse();
    assertThat(dltAttempts).hasValue(2);

    dltAvailable = true;
    boolean recovered = false;
    for (int attempt = 0; attempt < 3 && !recovered; attempt++) {
      recovered = fail(OFFSET, new IllegalStateException("recovered"));
    }
    assertThat(recovered).isTrue();
    assertThat(confirmedRecords).hasValue(1);

    assertThat(fail(OFFSET + 1, new OrderProjectionRejectedException("missing-amount"))).isTrue();
    assertThat(dltAttempts).hasValue(4);
    assertThat(confirmedRecords).hasValue(2);
  }

  @Test
  @DisplayName("DLT de detalle indisponible conserva la inesperada agotada")
  void should_keep_exhausted_unexpected_pending_when_detail_dlt_is_unavailable() {
    KafkaUtils.setConsumerGroupId("order-detail-projector");
    dltAvailable = false;

    fail(OFFSET, new IllegalStateException("first"));
    fail(OFFSET, new IllegalStateException("second"));
    fail(OFFSET, new IllegalStateException("third"));
    assertThat(fail(OFFSET, new IllegalStateException("fourth"))).isFalse();
    assertThat(dltAttempts).hasValue(1);

    assertThat(fail(OFFSET, new IllegalStateException("recovery wait"))).isFalse();
    assertThat(dltAttempts).hasValue(1);

    dltAvailable = true;
    boolean recovered = false;
    for (int attempt = 0; attempt < 3 && !recovered; attempt++) {
      recovered = fail(OFFSET, new IllegalStateException("recovered"));
    }
    assertThat(recovered).isTrue();
    assertThat(confirmedRecords).hasValue(1);
  }

  @Test
  @DisplayName("Un fallo de infraestructura envuelto se reintenta sin ir al DLT")
  void should_keep_retrying_when_infrastructure_failure_is_wrapped() {
    RuntimeException wrapped =
        new RuntimeException("listener", new DataAccessResourceFailureException("mongo caído"));

    for (int attempt = 0; attempt < 6; attempt++) {
      assertThat(fail(OFFSET, wrapped)).isFalse();
    }

    assertThat(dltAttempts).hasValue(0);
  }

  @Test
  @DisplayName("Un veneno envuelto va al DLT sin reintentos")
  void should_recover_without_retries_when_poison_failure_is_wrapped() {
    RuntimeException wrapped =
        new RuntimeException("listener", new OrderProjectionRejectedException("bad event"));

    assertThat(fail(OFFSET, wrapped)).isTrue();
    assertThat(dltAttempts).hasValue(1);
  }

  @Test
  @DisplayName("Cada grupo del manejador compartido conserva su propio presupuesto")
  void should_keep_budget_independent_when_groups_share_handler() {
    fail(OFFSET, new IllegalStateException("first"));
    fail(OFFSET, new IllegalStateException("second"));
    fail(OFFSET, new IllegalStateException("third"));
    assertThat(fail(OFFSET, new IllegalStateException("fourth"))).isTrue();

    KafkaUtils.setConsumerGroupId("order-detail-projector");
    assertThat(fail(OFFSET, new IllegalStateException("first"))).isFalse();
    assertThat(fail(OFFSET, new IllegalStateException("second"))).isFalse();
    assertThat(fail(OFFSET, new IllegalStateException("third"))).isFalse();
    assertThat(dltAttempts).hasValue(1);

    assertThat(fail(OFFSET, new IllegalStateException("fourth"))).isTrue();
    assertThat(dltAttempts).hasValue(2);

    KafkaUtils.setConsumerGroupId("daily-sales-projector");
    assertThat(fail(OFFSET, new IllegalStateException("first"))).isFalse();
    assertThat(dltAttempts).hasValue(2);
  }

  private boolean fail(long offset, Exception failure) {
    return handler.handleOne(failure, record(offset), null, container);
  }

  private static ConsumerRecord<String, String> record(long offset) {
    return new ConsumerRecord<>(TOPIC, PARTITION, offset, "key", "value");
  }
}

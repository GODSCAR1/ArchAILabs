package com.codeja.master_acdc.catalog.infrastructure.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import com.codeja.master_acdc.catalog.infrastructure.adapters.in.messaging.KafkaConsumerFailureHandling;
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
 * sin Kafka real: las decisiones de reintento y de DLT, no solo la política aislada.
 */
class OrderEventsConsumerConfigurationTest {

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
    KafkaUtils.setConsumerGroupId("catalog-service");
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
  @DisplayName("Cambiar de fallo inesperado de ventas no reinicia los reintentos")
  void should_recover_after_four_unexpected_failures_when_failure_type_changes() {
    assertThat(fail(OFFSET, new IllegalStateException("first"))).isFalse();
    assertThat(fail(OFFSET, new IllegalArgumentException("second"))).isFalse();
    assertThat(fail(OFFSET, new NullPointerException())).isFalse();
    assertThat(fail(OFFSET, new UnsupportedOperationException("fourth"))).isTrue();

    assertThat(dltAttempts).hasValue(1);
    assertThat(confirmedRecords).hasValue(1);
  }

  @Test
  @DisplayName("Infraestructura intercalada en ventas conserva el presupuesto de inesperadas")
  void should_keep_unexpected_budget_when_infrastructure_interleaves() {
    assertThat(fail(OFFSET, new IllegalStateException("first"))).isFalse();
    assertThat(fail(OFFSET, new NullPointerException())).isFalse();
    for (int attempt = 0; attempt < 5; attempt++) {
      assertThat(fail(OFFSET, new DataAccessResourceFailureException("mongo caído"))).isFalse();
    }

    assertThat(fail(OFFSET, new IllegalStateException("third"))).isFalse();
    assertThat(dltAttempts).hasValue(0);

    assertThat(fail(OFFSET, new IllegalStateException("fourth"))).isTrue();
    assertThat(dltAttempts).hasValue(1);
    assertThat(confirmedRecords).hasValue(1);
  }

  @Test
  @DisplayName("DLT de stock indisponible conserva el evento y bloquea el avance")
  void should_keep_event_pending_when_stock_dlt_is_unavailable() {
    KafkaUtils.setConsumerGroupId("catalog-service-stock");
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

    assertThat(fail(OFFSET + 1, new ClassCastException())).isTrue();
    assertThat(dltAttempts).hasValue(4);
    assertThat(confirmedRecords).hasValue(2);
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
    RuntimeException wrapped = new RuntimeException("listener", new ClassCastException());

    assertThat(fail(OFFSET, wrapped)).isTrue();
    assertThat(dltAttempts).hasValue(1);
  }

  @Test
  @DisplayName("Cada consumidor del manejador compartido conserva su propio presupuesto")
  void should_keep_budget_independent_when_consumers_share_handler() {
    fail(OFFSET, new IllegalStateException("first"));
    fail(OFFSET, new IllegalStateException("second"));
    fail(OFFSET, new IllegalStateException("third"));
    assertThat(fail(OFFSET, new IllegalStateException("fourth"))).isTrue();

    KafkaUtils.setConsumerGroupId("catalog-service-stock");
    assertThat(fail(OFFSET, new IllegalStateException("first"))).isFalse();
    assertThat(fail(OFFSET, new IllegalStateException("second"))).isFalse();
    assertThat(fail(OFFSET, new IllegalStateException("third"))).isFalse();
    assertThat(dltAttempts).hasValue(1);

    assertThat(fail(OFFSET, new IllegalStateException("fourth"))).isTrue();
    assertThat(dltAttempts).hasValue(2);
  }

  private boolean fail(long offset, Exception failure) {
    return handler.handleOne(failure, record(offset), null, container);
  }

  private static ConsumerRecord<String, String> record(long offset) {
    return new ConsumerRecord<>(TOPIC, PARTITION, offset, "key", "value");
  }
}

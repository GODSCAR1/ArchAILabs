package com.codeja.master_acdc.payments.infrastructure.adapters.in.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.codeja.master_acdc.payments.domain.exception.PaymentGatewayInfrastructureException;
import com.codeja.master_acdc.payments.infrastructure.adapters.in.messaging.KafkaConsumerFailurePolicy.RetryKey;
import com.codeja.master_acdc.payments.infrastructure.config.PaymentCheckoutKafkaConfiguration;
import io.github.resilience4j.bulkhead.Bulkhead;
import io.github.resilience4j.bulkhead.BulkheadFullException;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerGroupMetadata;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.TopicPartition;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.boot.kafka.autoconfigure.KafkaConnectionDetails;
import org.springframework.boot.kafka.autoconfigure.KafkaProperties;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.kafka.listener.FailedRecordProcessor;
import org.springframework.kafka.support.KafkaUtils;
import org.springframework.util.backoff.BackOffExecution;
import org.springframework.web.client.ResourceAccessException;

class KafkaConsumerFailureHandlingTest {
  private static final String GROUP = "payments-checkout";
  private static final String OTHER_GROUP = "payments-checkout-other";
  private static final String TOPIC = "payments.checkout-commands";
  private static final ConsumerRecord<String, String> RECORD =
      new ConsumerRecord<>(TOPIC, 0, 42L, "key", "value");

  private final KafkaConsumerFailureHandling handling = new KafkaConsumerFailureHandling();

  @BeforeEach
  void setConsumerGroup() {
    KafkaUtils.setConsumerGroupId(GROUP);
  }

  @AfterEach
  void clearConsumerGroup() {
    KafkaUtils.clearConsumerGroupId();
  }

  @Test
  @DisplayName("El manejador conecta la política y el recoverer del servicio")
  void should_connect_policy_listener_when_error_handler_is_created()
      throws ReflectiveOperationException {
    DefaultErrorHandler handler = handling.errorHandler((record, failure) -> {});

    var method = FailedRecordProcessor.class.getDeclaredMethod("getRetryListeners");
    method.setAccessible(true);
    List<?> listeners = (List<?>) method.invoke(handler);

    assertThat(listeners).hasSize(1);
    assertThat(listeners.get(0)).isSameAs(handling);
  }

  @Test
  @DisplayName("Infraestructura admitida se reintenta sin agotamiento")
  void should_retry_infrastructure_without_exhaustion_when_failure_is_recoverable() {
    handling.failedDelivery(RECORD, new DataAccessResourceFailureException("infra"), 1);
    assertThat(handling.takeNextWait()).isEqualTo(500L);

    handling.failedDelivery(RECORD, new DataAccessResourceFailureException("infra"), 2);
    assertThat(handling.takeNextWait()).isEqualTo(1_000L);
  }

  @Test
  @DisplayName("Inesperadas alternadas conservan el presupuesto del registro")
  void should_keep_unexpected_budget_when_failures_alternate() {
    handling.failedDelivery(RECORD, new IllegalStateException("first"), 1);
    assertThat(handling.takeNextWait()).isEqualTo(100L);
    handling.failedDelivery(RECORD, new DataAccessResourceFailureException("infra"), 2);
    assertThat(handling.takeNextWait()).isEqualTo(500L);
    handling.failedDelivery(RECORD, new NullPointerException(), 3);
    assertThat(handling.takeNextWait()).isEqualTo(200L);
    handling.failedDelivery(RECORD, new IllegalStateException("third"), 4);
    assertThat(handling.takeNextWait()).isEqualTo(400L);
    handling.failedDelivery(RECORD, new IllegalArgumentException("fourth"), 5);
    assertThat(handling.takeNextWait()).isEqualTo(BackOffExecution.STOP);
  }

  @Test
  @DisplayName("Un veneno prevalece sobre infraestructura envuelta")
  void should_stop_immediately_when_chain_contains_poison() {
    handling.failedDelivery(
        RECORD,
        new DataAccessResourceFailureException("infra", new ClassCastException("poison")),
        1);

    assertThat(handling.takeNextWait()).isEqualTo(BackOffExecution.STOP);
  }

  @Test
  @DisplayName("El éxito libera el presupuesto del registro")
  void should_reset_budget_when_record_is_recovered() {
    handling.failedDelivery(RECORD, new IllegalStateException("first"), 1);
    handling.failedDelivery(RECORD, new IllegalStateException("second"), 2);
    handling.failedDelivery(RECORD, new IllegalStateException("third"), 3);
    handling.takeNextWait();

    handling.recovered(RECORD, new IllegalStateException("done"));
    handling.failedDelivery(RECORD, new IllegalStateException("again"), 1);

    assertThat(handling.takeNextWait()).isEqualTo(100L);
  }

  @Test
  @DisplayName("DLT indisponible mantiene el registro y el presupuesto")
  void should_keep_budget_exhausted_when_recovery_fails() throws Exception {
    handling.failedDelivery(RECORD, new IllegalStateException("first"), 1);
    handling.failedDelivery(RECORD, new IllegalStateException("second"), 2);
    handling.failedDelivery(RECORD, new IllegalStateException("third"), 3);
    handling.failedDelivery(RECORD, new IllegalStateException("fourth"), 4);
    assertThat(handling.takeNextWait()).isEqualTo(BackOffExecution.STOP);

    handling.recoveryFailed(
        RECORD, new IllegalStateException("fourth"), new IllegalStateException("dlt"));
    assertThat(handling.isTracking(key(RECORD))).isTrue();
    handling.failedDelivery(RECORD, new DataAccessResourceFailureException("dlt down"), 5);
    assertThat(handling.takeNextWait()).isEqualTo(500L);
    handling.failedDelivery(RECORD, new IllegalStateException("still exhausted"), 6);

    assertThat(handling.takeNextWait()).isEqualTo(BackOffExecution.STOP);
    assertThat(handling.isTracking(key(RECORD))).isTrue();
  }

  @Test
  @DisplayName("La revocación libera el presupuesto de la asignación")
  void should_release_budget_when_partitions_are_revoked() {
    exhaustThreeUnexpectedFailures();

    handling.onPartitionsRevokedBeforeCommit(
        consumer(GROUP), List.of(new TopicPartition(TOPIC, 0)));
    handling.failedDelivery(RECORD, new IllegalStateException("new assignment"), 1);

    assertThat(handling.takeNextWait()).isEqualTo(100L);
  }

  @Test
  @DisplayName("El fin del hilo libera el presupuesto de la asignación")
  void should_release_budget_when_partitions_are_lost() {
    exhaustThreeUnexpectedFailures();

    handling.onPartitionsLost(consumer(GROUP), List.of(new TopicPartition(TOPIC, 0)));
    handling.failedDelivery(RECORD, new IllegalStateException("new thread"), 1);

    assertThat(handling.takeNextWait()).isEqualTo(100L);
  }

  @Test
  @DisplayName("La revocación de un grupo conserva el presupuesto de otro")
  void should_keep_other_group_budget_when_one_group_is_revoked() {
    RetryKey other = new RetryKey(OTHER_GROUP, TOPIC, 0, RECORD.offset());
    KafkaUtils.setConsumerGroupId(OTHER_GROUP);
    handling.failedDelivery(RECORD, new IllegalStateException("other first"), 1);
    assertThat(handling.takeNextWait()).isEqualTo(100L);

    KafkaUtils.setConsumerGroupId(GROUP);
    exhaustUnexpectedFailuresAndLeaveRecoveryPending();
    handling.onPartitionsRevokedBeforeCommit(
        consumer(GROUP), List.of(new TopicPartition(TOPIC, 0)));

    assertThat(handling.isTracking(other)).isTrue();
    assertThat(handling.isTracking(key(RECORD))).isFalse();

    KafkaUtils.setConsumerGroupId(OTHER_GROUP);
    handling.failedDelivery(RECORD, new IllegalStateException("other second"), 2);
    assertThat(handling.takeNextWait()).isEqualTo(200L);
  }

  @ParameterizedTest
  @EnumSource(LifecycleEnd.class)
  @DisplayName("Fin de procesamiento libera el presupuesto en memoria")
  void should_release_budget_when_processing_ends(LifecycleEnd end) {
    exhaustUnexpectedFailuresAndLeaveRecoveryPending();
    RetryKey key = key(RECORD);
    assertThat(handling.isTracking(key)).isTrue();

    endProcessing(end);

    assertThat(handling.isTracking(key)).isFalse();
    handling.failedDelivery(RECORD, new IllegalStateException("new assignment"), 1);
    assertThat(handling.takeNextWait()).isEqualTo(100L);
  }

  @Test
  @DisplayName("Cerrar el consumidor de Pagos libera su seguimiento")
  void should_release_tracking_when_payments_consumer_bean_is_destroyed() {
    AtomicReference<KafkaConsumerFailureHandling> destroyed = new AtomicReference<>();
    try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()) {
      KafkaConnectionDetails connectionDetails = () -> List.of("broker:9092");
      context.registerBean(KafkaProperties.class, KafkaProperties::new);
      context.registerBean(KafkaConnectionDetails.class, () -> connectionDetails);
      context.register(PaymentCheckoutKafkaConfiguration.class);
      context.refresh();
      destroyed.set(
          context.getBean("paymentsCheckoutFailureHandling", KafkaConsumerFailureHandling.class));
      leaveRecoveryPending(destroyed.get());

      assertThat(destroyed.get().isTracking(key(RECORD))).isTrue();
      assertThat(destroyed.get().hasTracking()).isTrue();
    }

    assertThat(destroyed.get().hasTracking()).isFalse();
  }

  private enum LifecycleEnd {
    RECOVERED,
    NEXT_OFFSET,
    REVOKED,
    LOST,
    CLOSED
  }

  private void exhaustUnexpectedFailuresAndLeaveRecoveryPending() {
    leaveRecoveryPending(handling);
  }

  private void leaveRecoveryPending(KafkaConsumerFailureHandling target) {
    for (int attempt = 0; attempt < 4; attempt++) {
      target.failedDelivery(
          RECORD, new IllegalStateException("unexpected " + attempt), attempt + 1);
      target.takeNextWait();
    }
    target.recoveryFailed(
        RECORD, new IllegalStateException("exhausted"), new IllegalStateException("dlt down"));
  }

  private void endProcessing(LifecycleEnd end) {
    Runnable ending =
        switch (end) {
          case RECOVERED ->
              () -> handling.recovered(RECORD, new IllegalStateException("dlt confirmed"));
          case NEXT_OFFSET ->
              () ->
                  handling.failedDelivery(
                      new ConsumerRecord<>(TOPIC, 0, 43L, "key", "next"),
                      new IllegalStateException("next record"),
                      1);
          case REVOKED ->
              () ->
                  handling.onPartitionsRevokedBeforeCommit(
                      consumer(GROUP), List.of(new TopicPartition(TOPIC, 0)));
          case LOST ->
              () ->
                  handling.onPartitionsLost(consumer(GROUP), List.of(new TopicPartition(TOPIC, 0)));
          case CLOSED -> handling::close;
        };
    ending.run();
  }

  @Test
  @DisplayName("Devolución fallida se reintenta como infraestructura")
  void should_retry_refund_failure_as_infrastructure_when_gateway_rejects() {
    List<Throwable> gatewayFailures =
        List.of(
            new ResourceAccessException(
                "read timeout", new java.net.http.HttpTimeoutException("read")),
            CallNotPermittedException.createCallNotPermittedException(
                CircuitBreaker.ofDefaults("paymentGateway")),
            BulkheadFullException.createBulkheadFullException(
                Bulkhead.ofDefaults("paymentGateway")));
    long[] expectedWaits = {500L, 1_000L, 2_000L, 4_000L, 8_000L, 16_000L, 30_000L, 30_000L};

    for (int attempt = 0; attempt < expectedWaits.length; attempt++) {
      Exception refundFailure =
          new PaymentGatewayInfrastructureException(
              "refund could not reach the payment gateway",
              gatewayFailures.get(attempt % gatewayFailures.size()));

      assertThat(KafkaConsumerFailurePolicy.classify(refundFailure))
          .isEqualTo(KafkaConsumerFailurePolicy.Category.INFRASTRUCTURE);
      handling.failedDelivery(RECORD, refundFailure, attempt + 1);
      assertThat(handling.takeNextWait())
          .as("la devolución nunca agota el presupuesto ni va al DLT")
          .isEqualTo(expectedWaits[attempt])
          .isNotEqualTo(BackOffExecution.STOP);
    }
  }

  private static RetryKey key(ConsumerRecord<String, String> record) {
    return new RetryKey(GROUP, record.topic(), record.partition(), record.offset());
  }

  private void exhaustThreeUnexpectedFailures() {
    handling.failedDelivery(RECORD, new IllegalStateException("first"), 1);
    handling.failedDelivery(RECORD, new IllegalStateException("second"), 2);
    handling.failedDelivery(RECORD, new IllegalStateException("third"), 3);
    handling.failedDelivery(RECORD, new IllegalStateException("fourth"), 4);
    assertThat(handling.takeNextWait()).isEqualTo(BackOffExecution.STOP);
  }

  private static Consumer<?, ?> consumer(String group) {
    Consumer<?, ?> consumer = mock(Consumer.class);
    when(consumer.groupMetadata()).thenReturn(new ConsumerGroupMetadata(group));
    return consumer;
  }
}

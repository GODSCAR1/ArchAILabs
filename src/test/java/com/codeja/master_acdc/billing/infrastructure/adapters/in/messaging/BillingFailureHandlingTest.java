package com.codeja.master_acdc.billing.infrastructure.adapters.in.messaging;

import static org.assertj.core.api.Assertions.assertThat;

import com.codeja.master_acdc.billing.domain.exception.InvoiceConflictException;
import java.util.List;
import java.util.UUID;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.util.backoff.BackOffExecution;

class BillingFailureHandlingTest {
  private static final String TOPIC = "billing.checkout-commands";

  private final BillingCheckoutFailureHandling handling = new BillingCheckoutFailureHandling();

  @Test
  @DisplayName("Inesperadas acumulan tres reintentos por registro")
  void should_exhaust_three_retries_when_fourth_unexpected_failure_occurs() {
    ConsumerRecord<String, String> record = record(0, 10L);
    BackOffExecution execution = handling.backOff().start();

    failure(record, new IllegalStateException("first"));
    assertThat(execution.nextBackOff()).isEqualTo(100L);
    failure(record, new NullPointerException());
    assertThat(execution.nextBackOff()).isEqualTo(200L);
    failure(record, new IllegalArgumentException("third"));
    assertThat(execution.nextBackOff()).isEqualTo(400L);
    failure(record, new IllegalStateException("fourth"));
    assertThat(execution.nextBackOff()).isEqualTo(BackOffExecution.STOP);
  }

  @Test
  @DisplayName("La infraestructura no consume ni reinicia las inesperadas")
  void should_keep_unexpected_budget_when_categories_alternate() {
    ConsumerRecord<String, String> record = record(0, 20L);
    BackOffExecution execution = handling.backOff().start();

    failure(record, new IllegalStateException("first"));
    assertThat(execution.nextBackOff()).isEqualTo(100L);
    failure(record, new DataAccessResourceFailureException("infra"));
    assertThat(execution.nextBackOff()).isEqualTo(500L);
    failure(record, new NullPointerException());
    assertThat(execution.nextBackOff()).isEqualTo(200L);
    failure(record, new DataAccessResourceFailureException("infra"));
    assertThat(execution.nextBackOff()).isEqualTo(1_000L);
    failure(record, new IllegalArgumentException("third"));
    assertThat(execution.nextBackOff()).isEqualTo(400L);
    failure(record, new IllegalStateException("fourth"));
    assertThat(execution.nextBackOff()).isEqualTo(BackOffExecution.STOP);
  }

  @Test
  @DisplayName("El presupuesto se aísla por grupo, topic, partición y offset")
  void should_keep_budgets_isolated_when_record_identity_differs() {
    BackOffExecution execution = handling.backOff().start();

    failure(record(0, 30L), new IllegalStateException("partition 0"));
    assertThat(execution.nextBackOff()).isEqualTo(100L);
    failure(record(1, 30L), new IllegalStateException("partition 1"));
    assertThat(execution.nextBackOff()).isEqualTo(100L);
    failure(record(0, 31L), new IllegalStateException("next offset"));
    assertThat(execution.nextBackOff()).isEqualTo(100L);
    failure(
        new ConsumerRecord<>("other.topic", 0, 30L, "key", "value"),
        new IllegalStateException("other topic"));
    assertThat(execution.nextBackOff()).isEqualTo(100L);
  }

  @Test
  @DisplayName("Completar un registro libera su presupuesto")
  void should_start_a_new_budget_when_record_is_recovered() {
    ConsumerRecord<String, String> record = record(0, 40L);
    BackOffExecution execution = handling.backOff().start();
    failure(record, new IllegalStateException("first"));
    execution.nextBackOff();

    handling.recovered(record, new IllegalStateException("first"));

    failure(record, new IllegalStateException("first again"));
    assertThat(execution.nextBackOff()).isEqualTo(100L);
  }

  @Test
  @DisplayName("Perder la asignación libera el presupuesto del grupo")
  void should_release_budget_when_partitions_are_revoked() {
    ConsumerRecord<String, String> record = record(0, 50L);
    BackOffExecution execution = handling.backOff().start();
    failure(record, new IllegalStateException("first"));
    execution.nextBackOff();

    handling.onPartitionsRevokedAfterCommit(null, List.of());

    failure(record, new IllegalStateException("first again"));
    assertThat(execution.nextBackOff()).isEqualTo(100L);
  }

  @Test
  @DisplayName("Cerrar el consumidor libera todo el presupuesto")
  void should_release_all_budget_when_consumer_is_closed() {
    ConsumerRecord<String, String> record = record(0, 60L);
    BackOffExecution execution = handling.backOff().start();
    failure(record, new IllegalStateException("first"));
    execution.nextBackOff();

    handling.close();

    failure(record, new IllegalStateException("first again"));
    assertThat(execution.nextBackOff()).isEqualTo(100L);
  }

  @Test
  @DisplayName("Un DLT fallido espera como infraestructura sin reiniciar el presupuesto")
  void should_keep_budget_when_dlt_delivery_fails() {
    ConsumerRecord<String, String> record = record(0, 70L);
    BackOffExecution execution = handling.backOff().start();
    for (int attempt = 0; attempt < 4; attempt++) {
      failure(record, new IllegalStateException("unexpected " + attempt));
      execution.nextBackOff();
    }

    handling.recoveryFailed(
        record, new IllegalStateException("unexpected"), new IllegalStateException("dlt down"));
    failure(record, new DataAccessResourceFailureException("dlt down"));
    assertThat(execution.nextBackOff()).isEqualTo(500L);

    failure(record, new IllegalStateException("still exhausted"));
    assertThat(execution.nextBackOff()).isEqualTo(BackOffExecution.STOP);
  }

  @Test
  @DisplayName("Un fallo de integridad se trata como inesperado, no como infraestructura")
  void should_recover_when_integrity_error_repeats() {
    ConsumerRecord<String, String> record = record(0, 80L);
    BackOffExecution execution = handling.backOff().start();

    failure(record, new DataIntegrityViolationException("integrity"));
    assertThat(execution.nextBackOff()).isEqualTo(100L);
  }

  @Test
  @DisplayName("Veneno no tiene reintentos")
  void should_recover_immediately_when_command_is_rejected() {
    ConsumerRecord<String, String> record = record(0, 90L);
    BackOffExecution execution = handling.backOff().start();

    failure(record, new BillingCommandRejectedException("type"));
    assertThat(execution.nextBackOff()).isEqualTo(BackOffExecution.STOP);

    failure(record, new InvoiceConflictException(UUID.randomUUID()));
    assertThat(execution.nextBackOff()).isEqualTo(BackOffExecution.STOP);
  }

  private void failure(ConsumerRecord<String, String> record, Exception exception) {
    handling.failedDelivery(record, exception, 1);
  }

  private static ConsumerRecord<String, String> record(int partition, long offset) {
    return new ConsumerRecord<>(TOPIC, partition, offset, UUID.randomUUID().toString(), "value");
  }
}

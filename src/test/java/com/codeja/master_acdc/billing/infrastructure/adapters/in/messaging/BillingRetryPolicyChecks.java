package com.codeja.master_acdc.billing.infrastructure.adapters.in.messaging;

import static org.assertj.core.api.Assertions.assertThat;

import com.codeja.master_acdc.billing.domain.exception.InvoiceConflictException;
import java.util.List;
import java.util.UUID;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.util.backoff.BackOffExecution;

/** Comprobaciones de la política local de fallos compartidas por los IT del participante. */
public final class BillingRetryPolicyChecks {

  private BillingRetryPolicyChecks() {}

  public static void assertRetryPolicy() {
    try (BillingCheckoutFailureHandling policy = new BillingCheckoutFailureHandling()) {
      assertPoison(policy);
      assertUnexpected(policy);
      assertInfrastructure(policy);
      assertAlternatedBudget(policy);
    }
  }

  private static void assertPoison(BillingCheckoutFailureHandling policy) {
    var execution = policy.backOff().start();
    policy.failedDelivery(record(90), new BillingCommandRejectedException("type"), 1);
    assertThat(execution.nextBackOff()).isEqualTo(BackOffExecution.STOP);
    policy.failedDelivery(record(91), new InvoiceConflictException(UUID.randomUUID()), 1);
    assertThat(execution.nextBackOff()).isEqualTo(BackOffExecution.STOP);
  }

  private static void assertUnexpected(BillingCheckoutFailureHandling policy) {
    var unexpected = policy.backOff().start();
    for (long wait : List.of(100L, 200L, 400L)) {
      policy.failedDelivery(record(92), new IllegalStateException("unexpected"), 1);
      assertThat(unexpected.nextBackOff()).isEqualTo(wait);
    }
    policy.failedDelivery(record(92), new IllegalStateException("unexpected"), 1);
    assertThat(unexpected.nextBackOff()).isEqualTo(BackOffExecution.STOP);
  }

  private static void assertInfrastructure(BillingCheckoutFailureHandling policy) {
    var infrastructure = policy.backOff().start();
    for (long wait : List.of(500L, 1_000L, 2_000L, 4_000L, 8_000L, 16_000L, 30_000L, 30_000L)) {
      policy.failedDelivery(record(93), new DataAccessResourceFailureException("infra"), 1);
      assertThat(infrastructure.nextBackOff()).as("infraestructura no se agota").isEqualTo(wait);
    }
  }

  private static void assertAlternatedBudget(BillingCheckoutFailureHandling policy) {
    var alternated = policy.backOff().start();
    policy.failedDelivery(record(94), new IllegalStateException("first"), 1);
    assertThat(alternated.nextBackOff()).isEqualTo(100L);
    policy.failedDelivery(record(94), new DataAccessResourceFailureException("infra"), 1);
    assertThat(alternated.nextBackOff()).isEqualTo(500L);
    policy.failedDelivery(record(94), new IllegalStateException("second"), 1);
    assertThat(alternated.nextBackOff()).isEqualTo(200L);
    policy.failedDelivery(record(94), new DataAccessResourceFailureException("infra"), 1);
    assertThat(alternated.nextBackOff()).isEqualTo(1_000L);
    policy.failedDelivery(record(94), new IllegalStateException("third"), 1);
    assertThat(alternated.nextBackOff()).isEqualTo(400L);
    policy.failedDelivery(record(94), new IllegalStateException("fourth"), 1);
    assertThat(alternated.nextBackOff()).isEqualTo(BackOffExecution.STOP);
  }

  private static ConsumerRecord<String, String> record(long offset) {
    return new ConsumerRecord<>(BillingCommandListener.TOPIC, 0, offset, "key", "{}");
  }
}

package com.codeja.master_acdc.billing;

import static org.assertj.core.api.Assertions.assertThat;

import com.codeja.master_acdc.IntegrationTest;
import com.codeja.master_acdc.billing.domain.event.InvoiceIssued;
import com.codeja.master_acdc.billing.domain.port.PublishInvoiceEvents;
import io.micrometer.tracing.Span;
import io.micrometer.tracing.Tracer;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

class BillingOutboxTraceIT extends IntegrationTest {
  @Autowired private PublishInvoiceEvents events;
  @Autowired private Tracer tracer;
  @Autowired private JdbcTemplate jdbc;
  @Autowired private PlatformTransactionManager manager;

  @Test
  @DisplayName("Contexto y mensaje se confirman juntos")
  void should_store_trace_context_when_invoice_reply_is_written() {
    UUID saga = UUID.randomUUID();
    Span span = tracer.nextSpan().name("billing-write").start();
    try (Tracer.SpanInScope ignored = tracer.withSpan(span)) {
      events.publish(List.of(new InvoiceIssued(UUID.randomUUID(), saga, Instant.now())));
    } finally {
      span.end();
    }

    assertThat(traceparent(saga)).startsWith("00-" + span.context().traceId() + "-");
  }

  @Test
  @DisplayName("Contexto y mensaje se confirman juntos")
  void should_keep_nothing_publishable_when_context_and_message_roll_back() {
    UUID saga = UUID.randomUUID();
    new TransactionTemplate(manager)
        .executeWithoutResult(
            status -> {
              Span span = tracer.nextSpan().name("billing-rollback").start();
              try (Tracer.SpanInScope ignored = tracer.withSpan(span)) {
                events.publish(List.of(new InvoiceIssued(UUID.randomUUID(), saga, Instant.now())));
              } finally {
                span.end();
              }
              status.setRollbackOnly();
            });

    assertThat(count(saga)).isZero();
  }

  @Test
  @DisplayName("Mensajes anteriores siguen publicándose")
  void should_store_null_context_when_there_is_no_span() {
    UUID saga = UUID.randomUUID();
    events.publish(List.of(new InvoiceIssued(UUID.randomUUID(), saga, Instant.now())));

    assertThat(traceparent(saga)).isNull();
  }

  private String traceparent(UUID saga) {
    return jdbc.queryForObject(
        "select traceparent from billing_checkout_outbox where saga_id = ?", String.class, saga);
  }

  private long count(UUID saga) {
    return jdbc.queryForObject(
        "select count(*) from billing_checkout_outbox where saga_id = ?", Long.class, saga);
  }
}

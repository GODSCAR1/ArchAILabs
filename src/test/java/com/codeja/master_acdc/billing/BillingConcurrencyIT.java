package com.codeja.master_acdc.billing;

import static org.assertj.core.api.Assertions.assertThat;

import com.codeja.master_acdc.IntegrationTest;
import com.codeja.master_acdc.billing.application.port.InvoiceDetail;
import com.codeja.master_acdc.billing.application.port.IssueInvoiceCommand;
import com.codeja.master_acdc.billing.application.port.IssueInvoiceUseCase;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

class BillingConcurrencyIT extends IntegrationTest {
  private static final Instant AT = Instant.parse("2026-12-08T10:00:01Z");

  @Autowired private IssueInvoiceUseCase issueInvoice;
  @Autowired private JdbcTemplate jdbc;

  @Test
  @DisplayName("Dos comandos concurrentes emiten una sola factura")
  void should_keep_single_invoice_when_same_saga_commands_run_concurrently() throws Exception {
    Mockito.doReturn(AT).when(spiedClock).instant();
    UUID sagaId = UUID.randomUUID();
    UUID orderId = UUID.randomUUID();
    IssueInvoiceCommand command =
        new IssueInvoiceCommand(sagaId, orderId, new BigDecimal("25.30"), "COP");

    List<InvoiceDetail> details =
        runConcurrently(() -> issueInvoice.issue(command), () -> issueInvoice.issue(command));

    assertThat(invoices(sagaId)).isEqualTo(1);
    assertThat(replies(sagaId)).isEqualTo(2);
    assertThat(details).extracting(InvoiceDetail::issuedAt).containsOnly(AT);
    assertThat(details).extracting(InvoiceDetail::invoiceId).containsOnly(sagaId);
    assertThat(issuedAt(sagaId)).isEqualTo(AT);
    assertThat(outboxIssuedAt(sagaId)).containsOnly(AT.toString());
  }

  private List<InvoiceDetail> runConcurrently(
      Callable<InvoiceDetail> first, Callable<InvoiceDetail> second) throws Exception {
    CountDownLatch ready = new CountDownLatch(2);
    CountDownLatch start = new CountDownLatch(1);
    try (ExecutorService executor = Executors.newFixedThreadPool(2)) {
      Future<InvoiceDetail> one = executor.submit(barrier(ready, start, first));
      Future<InvoiceDetail> two = executor.submit(barrier(ready, start, second));
      ready.await();
      start.countDown();
      return List.of(one.get(), two.get());
    }
  }

  private static Callable<InvoiceDetail> barrier(
      CountDownLatch ready, CountDownLatch start, Callable<InvoiceDetail> action) {
    return () -> {
      ready.countDown();
      start.await();
      return action.call();
    };
  }

  private int invoices(UUID sagaId) {
    return jdbc.queryForObject(
        "select count(*) from billing_invoice where saga_id = ?", Integer.class, sagaId);
  }

  private int replies(UUID sagaId) {
    return jdbc.queryForObject(
        "select count(*) from billing_checkout_outbox where saga_id = ?", Integer.class, sagaId);
  }

  private Instant issuedAt(UUID sagaId) {
    return jdbc.queryForObject(
            "select issued_at from billing_invoice where saga_id = ?",
            java.time.OffsetDateTime.class,
            sagaId)
        .toInstant();
  }

  private List<String> outboxIssuedAt(UUID sagaId) {
    return jdbc.queryForList(
        """
        select message #>> '{payload,issuedAt}' from billing_checkout_outbox where saga_id = ?
        """,
        String.class,
        sagaId);
  }
}

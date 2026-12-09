package com.codeja.master_acdc.billing;

import static org.assertj.core.api.Assertions.assertThat;

import com.codeja.master_acdc.IntegrationTest;
import com.codeja.master_acdc.billing.application.port.IssueInvoiceCommand;
import com.codeja.master_acdc.billing.application.port.IssueInvoiceUseCase;
import com.codeja.master_acdc.billing.domain.model.Invoice;
import com.codeja.master_acdc.billing.domain.port.Invoices;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

class BillingIdempotencyIT extends IntegrationTest {
  private static final Instant FIRST = Instant.parse("2026-12-08T10:00:01Z");
  private static final Instant LATER = Instant.parse("2026-12-09T18:30:00Z");

  @Autowired private IssueInvoiceUseCase issueInvoice;
  @Autowired private Invoices invoices;
  @Autowired private JdbcTemplate jdbc;
  @Autowired private PlatformTransactionManager manager;

  @Test
  @DisplayName("Duplicados conservan factura y fecha originales")
  void should_keep_original_date_when_duplicate_arrives_with_advanced_clock() {
    Mockito.doReturn(FIRST).when(spiedClock).instant();
    UUID sagaId = UUID.randomUUID();
    UUID orderId = UUID.randomUUID();
    IssueInvoiceCommand command =
        new IssueInvoiceCommand(sagaId, orderId, new BigDecimal("25.30"), "COP");
    issueInvoice.issue(command);

    Mockito.doReturn(LATER).when(spiedClock).instant();
    issueInvoice.issue(command);

    assertThat(invoices(sagaId)).isEqualTo(1);
    assertThat(replies(sagaId)).isEqualTo(2);
    assertThat(issuedAt(sagaId)).isEqualTo(FIRST);
    assertThat(issuedAtInReplies(sagaId)).containsOnly(FIRST.toString());
    assertThat(eventIds(sagaId)).doesNotHaveDuplicates();
  }

  @Test
  @DisplayName("Duplicados conservan factura y fecha originales")
  void should_keep_original_date_when_invoice_is_reloaded_with_advanced_clock() {
    Mockito.doReturn(FIRST).when(spiedClock).instant();
    UUID sagaId = UUID.randomUUID();
    UUID orderId = UUID.randomUUID();
    invoice(sagaId, orderId);

    Mockito.doReturn(LATER).when(spiedClock).instant();
    Invoice reloaded =
        new TransactionTemplate(manager)
            .execute(status -> invoices.findForUpdate(sagaId).orElseThrow());

    assertThat(reloaded.issuedAt()).isEqualTo(FIRST);
    assertThat(reloaded.total()).isEqualByComparingTo("25.30");
  }

  private void invoice(UUID sagaId, UUID orderId) {
    issueInvoice.issue(new IssueInvoiceCommand(sagaId, orderId, new BigDecimal("25.30"), "COP"));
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

  private List<String> issuedAtInReplies(UUID sagaId) {
    return jdbc.queryForList(
        """
        select message #>> '{payload,issuedAt}' from billing_checkout_outbox where saga_id = ?
        """,
        String.class,
        sagaId);
  }

  private List<String> eventIds(UUID sagaId) {
    return jdbc.queryForList(
        "select message ->> 'eventId' from billing_checkout_outbox where saga_id = ?",
        String.class,
        sagaId);
  }
}

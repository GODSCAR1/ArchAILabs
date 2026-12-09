package com.codeja.master_acdc.billing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.codeja.master_acdc.IntegrationTest;
import com.codeja.master_acdc.billing.application.port.IssueInvoiceCommand;
import com.codeja.master_acdc.billing.application.port.IssueInvoiceUseCase;
import com.codeja.master_acdc.billing.domain.model.Invoice;
import com.codeja.master_acdc.billing.domain.model.InvoiceIdentity;
import com.codeja.master_acdc.billing.domain.port.Invoices;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.TransientDataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

class BillingPersistenceIT extends IntegrationTest {
  private static final Instant ISSUED_AT = Instant.parse("2026-12-08T10:00:01Z");

  @Autowired private Invoices invoices;
  @Autowired private IssueInvoiceUseCase issueInvoice;
  @Autowired private JdbcTemplate jdbc;
  @Autowired private DataSource dataSource;
  @Autowired private PlatformTransactionManager manager;

  @Test
  @DisplayName("Factura y respuesta se leen con sus datos originales")
  void should_keep_invoice_when_it_is_saved_and_read() {
    UUID sagaId = UUID.randomUUID();
    UUID orderId = UUID.randomUUID();
    Invoice invoice =
        Invoice.place(
            new InvoiceIdentity(sagaId, orderId, new BigDecimal("25.30"), "COP"), ISSUED_AT);

    inTransaction(() -> invoices.save(invoice));

    Optional<Invoice> found = inTransaction(() -> invoices.findForUpdate(sagaId));
    assertThat(found).isPresent();
    assertThat(found.orElseThrow().invoiceId()).isEqualTo(sagaId);
    assertThat(found.orElseThrow().orderId()).isEqualTo(orderId);
    assertThat(found.orElseThrow().total()).isEqualByComparingTo("25.30");
    assertThat(found.orElseThrow().currency()).isEqualTo("COP");
    assertThat(found.orElseThrow().issuedAt()).isEqualTo(ISSUED_AT);
    assertThat(found.orElseThrow().pullEvents()).isEmpty();
  }

  @Test
  @DisplayName("Guardar no sobrescribe una factura ya emitida")
  void should_not_overwrite_invoice_when_same_saga_is_saved_again() {
    UUID sagaId = UUID.randomUUID();
    UUID orderId = UUID.randomUUID();
    Invoice original =
        Invoice.place(
            new InvoiceIdentity(sagaId, orderId, new BigDecimal("25.30"), "COP"), ISSUED_AT);
    Invoice later =
        Invoice.place(
            new InvoiceIdentity(sagaId, orderId, new BigDecimal("99.99"), "COP"), ISSUED_AT);
    inTransaction(() -> invoices.save(original));

    inTransaction(() -> invoices.save(later));

    assertThat(inTransaction(() -> invoices.findForUpdate(sagaId)).orElseThrow().total())
        .isEqualByComparingTo("25.30");
  }

  @Test
  @DisplayName("La lectura bloqueada abandona como infraestructura cuando la saga está bloqueada")
  void should_fail_as_infrastructure_when_saga_is_locked() throws Exception {
    UUID sagaId = UUID.randomUUID();
    UUID orderId = UUID.randomUUID();
    try (var connection = dataSource.getConnection()) {
      connection.setAutoCommit(false);
      try (var statement =
          connection.prepareStatement("select pg_advisory_xact_lock(hashtextextended(?, 0))")) {
        statement.setString(1, "billing:" + sagaId);
        statement.execute();
      }
      assertThatThrownBy(
              () ->
                  issueInvoice.issue(
                      new IssueInvoiceCommand(sagaId, orderId, new BigDecimal("25.30"), "COP")))
          .isInstanceOf(TransientDataAccessException.class);
      assertThat(invoices(sagaId)).isZero();
      assertThat(replies(sagaId)).isZero();
      connection.rollback();
    }

    issueInvoice.issue(new IssueInvoiceCommand(sagaId, orderId, new BigDecimal("25.30"), "COP"));
    assertThat(invoices(sagaId)).isEqualTo(1);
    assertThat(replies(sagaId)).isEqualTo(1);
  }

  private <T> T inTransaction(java.util.function.Supplier<T> action) {
    return new TransactionTemplate(manager).execute(status -> action.get());
  }

  private void inTransaction(Runnable action) {
    new TransactionTemplate(manager).executeWithoutResult(status -> action.run());
  }

  private int invoices(UUID sagaId) {
    return jdbc.queryForObject(
        "select count(*) from billing_invoice where saga_id = ?", Integer.class, sagaId);
  }

  private int replies(UUID sagaId) {
    return jdbc.queryForObject(
        "select count(*) from billing_checkout_outbox where saga_id = ?", Integer.class, sagaId);
  }
}

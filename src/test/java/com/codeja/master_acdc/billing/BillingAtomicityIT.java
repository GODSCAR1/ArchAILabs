package com.codeja.master_acdc.billing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.codeja.master_acdc.IntegrationTest;
import com.codeja.master_acdc.billing.application.port.IssueInvoiceCommand;
import com.codeja.master_acdc.billing.application.port.IssueInvoiceUseCase;
import java.math.BigDecimal;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;

class BillingAtomicityIT extends IntegrationTest {
  @Autowired private IssueInvoiceUseCase issueInvoice;
  @Autowired private JdbcTemplate jdbc;

  @Test
  @DisplayName("Fallo de respuesta revierte la emisión")
  void should_rollback_invoice_when_reply_record_fails() {
    UUID sagaId = UUID.randomUUID();
    UUID orderId = UUID.randomUUID();
    fail("billing_checkout_outbox", "fail_billing_reply");

    try {
      assertThatThrownBy(() -> issue(sagaId, orderId, "25.30"))
          .isInstanceOf(DataIntegrityViolationException.class);
      assertThat(invoices(sagaId)).isZero();
      assertThat(replies(sagaId)).isZero();
    } finally {
      drop("billing_checkout_outbox", "fail_billing_reply");
    }

    issue(sagaId, orderId, "25.30");
    assertThat(invoices(sagaId)).isEqualTo(1);
    assertThat(replies(sagaId)).isEqualTo(1);
  }

  @Test
  @DisplayName("Fallo de respuesta revierte la emisión")
  void should_rollback_invoice_when_invoice_record_fails() {
    UUID sagaId = UUID.randomUUID();
    UUID orderId = UUID.randomUUID();
    fail("billing_invoice", "fail_billing_invoice");

    try {
      assertThatThrownBy(() -> issue(sagaId, orderId, "25.30"))
          .isInstanceOf(DataIntegrityViolationException.class);
      assertThat(invoices(sagaId)).isZero();
      assertThat(replies(sagaId)).isZero();
    } finally {
      drop("billing_invoice", "fail_billing_invoice");
    }
  }

  private void issue(UUID sagaId, UUID orderId, String total) {
    issueInvoice.issue(new IssueInvoiceCommand(sagaId, orderId, new BigDecimal(total), "COP"));
  }

  private void fail(String table, String constraint) {
    jdbc.execute(
        "alter table " + table + " add constraint " + constraint + " check (false) not valid");
  }

  private void drop(String table, String constraint) {
    jdbc.execute("alter table " + table + " drop constraint if exists " + constraint);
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

package com.codeja.master_acdc.ordering;

import static org.assertj.core.api.Assertions.assertThat;

import com.codeja.master_acdc.ordering.domain.checkout.CheckoutReply;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class CheckoutInvoiceTimeoutIT extends CheckoutTimeoutSupport {

  @Test
  @DisplayName("Vencimiento de factura reenvía y renueva el plazo")
  void should_resend_invoice_and_renew_deadline_when_invoice_timeout_expires() throws Exception {
    UUID saga = accepted(2);
    settleCheckout();
    assertThat(sagaState(saga)).isEqualTo("CAPTURING_PAYMENT");
    handleReply.handle(new CheckoutReply.PaymentCaptured(saga));
    assertThat(sagaState(saga)).isEqualTo("ISSUING_INVOICE");
    assertThat(orderStatus(saga)).isEqualTo("PAID");
    assertThat(available(product)).isEqualTo(8);
    Instant firstDeadline = deadline(saga);
    List<UUID> firstCommands = invoiceEvents(saga);
    assertThat(firstCommands).hasSize(1);

    advanceToDeadline(saga);
    checkoutTimeoutJob.runOnce();

    assertThat(sagaState(saga)).isEqualTo("ISSUING_INVOICE");
    assertThat(retries(saga)).isEqualTo(1);
    assertThat(deadline(saga)).isAfter(firstDeadline);
    List<UUID> resent = invoiceEvents(saga);
    assertThat(resent).hasSize(2).contains(firstCommands.getFirst());
    assertThat(resent.getLast()).isNotEqualTo(firstCommands.getFirst());
    assertThat(orderStatus(saga)).isEqualTo("PAID");
    assertThat(available(product)).isEqualTo(8);
    assertThat(commandsOfType(saga, "CapturePayment")).isEqualTo(1);
    assertThat(commandsOfType(saga, "RefundPayment")).isZero();
    assertThat(commandsOfType(saga, "ReleaseStock")).isZero();
    assertThat(steps(saga))
        .doesNotContain("INVOICE_RETRY_WARNING")
        .doesNotContain("PAYMENT_TIMEOUT");
    assertThat(invoiceRows(saga)).isEmpty();
  }

  private int retries(UUID saga) {
    return jdbc.queryForObject(
        "select retries from checkout_saga where id = ?", Integer.class, saga);
  }

  private List<UUID> invoiceEvents(UUID saga) {
    return jdbc.queryForList(
        """
        select event_id from checkout_command_outbox
        where saga_id = ? and message->>'type' = 'IssueInvoice'
        order by id
        """,
        UUID.class,
        saga);
  }

  private int commandsOfType(UUID saga, String type) {
    return jdbc.queryForObject(
        """
        select count(*) from checkout_command_outbox
        where saga_id = ? and message->>'type' = ?
        """,
        Integer.class,
        saga,
        type);
  }

  private List<String> steps(UUID orderId) {
    return progressRows(orderId).stream().map(ProgressRow::step).toList();
  }
}

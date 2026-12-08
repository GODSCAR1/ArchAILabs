package com.codeja.master_acdc.ordering;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.codeja.master_acdc.ordering.domain.checkout.CheckoutReply;
import com.codeja.master_acdc.ordering.domain.model.Order;
import com.codeja.master_acdc.ordering.domain.model.OrderLine;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;

class CheckoutInvoiceAtomicityIT extends CheckoutSupport {
  private static final UUID PRODUCT = UUID.fromString("11111111-1111-1111-1111-111111111111");
  private static final String BLOCK_INVOICE =
      "alter table checkout_command_outbox add constraint no_invoice_command_test "
          + "check ((message->>'type') <> 'IssueInvoice') not valid";

  @Test
  @DisplayName("Fallo al encolar la factura revierte el avance")
  void should_rollback_advance_when_invoice_command_insert_fails() {
    Order order = pendingOrder(List.of(new OrderLine(PRODUCT, 2)));
    stock(PRODUCT, 10);
    UUID saga = UUID.randomUUID();
    start(saga, order, "25.30");
    settleCheckout();
    List<String> before = steps(order.id());
    jdbc.execute(BLOCK_INVOICE);
    try {
      assertThatThrownBy(() -> handleReply.handle(new CheckoutReply.PaymentCaptured(saga)))
          .isInstanceOf(DataIntegrityViolationException.class);
    } finally {
      jdbc.execute("alter table checkout_command_outbox drop constraint no_invoice_command_test");
    }

    assertThat(sagaState(saga)).isEqualTo("CAPTURING_PAYMENT");
    assertThat(orderStatus(order.id())).isEqualTo("PENDING");
    assertThat(steps(order.id())).isEqualTo(before);
    assertThat(commandsOfType(saga, "IssueInvoice")).isZero();
    assertThat(events(order.id())).isEmpty();

    handleReply.handle(new CheckoutReply.PaymentCaptured(saga));
    assertThat(sagaState(saga)).isEqualTo("ISSUING_INVOICE");
    assertThat(commandsOfType(saga, "IssueInvoice")).isEqualTo(1);
    assertThat(events(order.id())).containsExactly("order.confirmed.v1");

    settleCheckout();
    assertThat(sagaState(saga)).isEqualTo("COMPLETED");
    assertThat(invoiceRows(saga)).singleElement();
    assertThat(commandsOfType(saga, "CapturePayment")).isEqualTo(1);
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

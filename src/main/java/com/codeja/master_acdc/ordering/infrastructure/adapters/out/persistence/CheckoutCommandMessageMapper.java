package com.codeja.master_acdc.ordering.infrastructure.adapters.out.persistence;

import com.codeja.master_acdc.ordering.domain.checkout.CheckoutCommand;
import com.codeja.master_acdc.ordering.domain.model.OrderLine;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;
import java.util.regex.Pattern;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/** Sobre contractual v1 de los cuatro comandos remotos y su destino (docs/events.md). */
final class CheckoutCommandMessageMapper {
  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final BigDecimal MAX_TOTAL = new BigDecimal("99999999999999999.99");
  private static final BigDecimal CENT = new BigDecimal("0.01");
  private static final Pattern CURRENCY = Pattern.compile("^[A-Z]{3}$");

  private CheckoutCommandMessageMapper() {}

  static CheckoutCommandMessage toMessage(
      UUID eventId, Instant occurredAt, CheckoutCommand command) {
    Routed routed = route(command);
    ObjectNode envelope = envelope(eventId, occurredAt, command, routed.type());
    envelope.set("payload", payload(command));
    return new CheckoutCommandMessage(routed.topic(), JSON.writeValueAsString(envelope));
  }

  private static Routed route(CheckoutCommand command) {
    return switch (command) {
      case CheckoutCommand.ReserveStock ignored ->
          new Routed("inventory.checkout-commands", "ReserveStock");
      case CheckoutCommand.ReleaseStock ignored ->
          new Routed("inventory.checkout-commands", "ReleaseStock");
      case CheckoutCommand.CapturePayment ignored ->
          new Routed("payments.checkout-commands", "CapturePayment");
      case CheckoutCommand.RefundPayment ignored ->
          new Routed("payments.checkout-commands", "RefundPayment");
      case CheckoutCommand.IssueInvoice ignored ->
          new Routed("billing.checkout-commands", "IssueInvoice");
      case CheckoutCommand.ConfirmOrder ignored ->
          throw new IllegalArgumentException("local checkout commands are not enqueued");
      case CheckoutCommand.RejectOrder ignored ->
          throw new IllegalArgumentException("local checkout commands are not enqueued");
      case CheckoutCommand.WarnInvoiceRetry ignored ->
          throw new IllegalArgumentException("local checkout commands are not enqueued");
      case CheckoutCommand.AlertCompensationStuck ignored ->
          throw new IllegalArgumentException("local checkout commands are not enqueued");
    };
  }

  private static ObjectNode envelope(
      UUID eventId, Instant occurredAt, CheckoutCommand command, String type) {
    ObjectNode envelope = JSON.createObjectNode();
    envelope.put("eventId", eventId.toString());
    envelope.put("type", type);
    envelope.put("version", 1);
    envelope.put("occurredAt", occurredAt.toString());
    envelope.put("sagaId", command.sagaId().toString());
    envelope.put("orderId", orderId(command).toString());
    return envelope;
  }

  private static ObjectNode payload(CheckoutCommand command) {
    return switch (command) {
      case CheckoutCommand.ReserveStock reservation -> lines(reservation.lines());
      case CheckoutCommand.CapturePayment capture -> capture(capture);
      case CheckoutCommand.IssueInvoice invoice -> invoice(invoice);
      case CheckoutCommand.ReleaseStock ignored -> JSON.createObjectNode();
      case CheckoutCommand.RefundPayment ignored -> JSON.createObjectNode();
      case CheckoutCommand.ConfirmOrder ignored ->
          throw new IllegalArgumentException("local checkout commands have no payload");
      case CheckoutCommand.RejectOrder ignored ->
          throw new IllegalArgumentException("local checkout commands have no payload");
      case CheckoutCommand.WarnInvoiceRetry ignored ->
          throw new IllegalArgumentException("local checkout commands have no payload");
      case CheckoutCommand.AlertCompensationStuck ignored ->
          throw new IllegalArgumentException("local checkout commands have no payload");
    };
  }

  private static ObjectNode lines(java.util.List<OrderLine> lines) {
    ObjectNode payload = JSON.createObjectNode();
    ArrayNode array = payload.putArray("lines");
    lines.forEach(
        line ->
            array
                .addObject()
                .put("productId", line.productId().toString())
                .put("quantity", line.quantity()));
    return payload;
  }

  private static ObjectNode capture(CheckoutCommand.CapturePayment capture) {
    return amount(capture.total(), capture.currency());
  }

  private static ObjectNode invoice(CheckoutCommand.IssueInvoice invoice) {
    return amount(invoice.total(), invoice.currency());
  }

  private static ObjectNode amount(BigDecimal total, java.util.Currency currency) {
    validateTotal(total);
    if (!CURRENCY.matcher(currency.getCurrencyCode()).matches()) {
      throw new IllegalArgumentException("checkout currency is outside the contract");
    }
    ObjectNode payload = JSON.createObjectNode();
    payload.put("total", total);
    payload.put("currency", currency.getCurrencyCode());
    return payload;
  }

  /** Comprobación exacta: no redondea y admite ceros decimales adicionales como 25.3000. */
  static void validateTotal(BigDecimal total) {
    if (total.signum() < 0
        || total.compareTo(MAX_TOTAL) > 0
        || total.remainder(CENT).signum() != 0) {
      throw new IllegalArgumentException("total is outside the contractual range");
    }
  }

  private static UUID orderId(CheckoutCommand command) {
    return switch (command) {
      case CheckoutCommand.ReserveStock reservation -> reservation.orderId();
      case CheckoutCommand.CapturePayment capture -> capture.orderId();
      case CheckoutCommand.RefundPayment refund -> refund.orderId();
      case CheckoutCommand.ReleaseStock release -> release.orderId();
      case CheckoutCommand.IssueInvoice invoice -> invoice.orderId();
      case CheckoutCommand.ConfirmOrder ignored ->
          throw new IllegalArgumentException("local checkout commands have no order identity");
      case CheckoutCommand.RejectOrder ignored ->
          throw new IllegalArgumentException("local checkout commands have no order identity");
      case CheckoutCommand.WarnInvoiceRetry ignored ->
          throw new IllegalArgumentException("local checkout commands have no order identity");
      case CheckoutCommand.AlertCompensationStuck ignored ->
          throw new IllegalArgumentException("local checkout commands have no order identity");
    };
  }

  private record Routed(String topic, String type) {}
}

record CheckoutCommandMessage(String topic, String message) {}

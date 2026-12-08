package com.codeja.master_acdc.billing.infrastructure.adapters.in.messaging;

import com.codeja.master_acdc.billing.application.port.IssueInvoiceCommand;
import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.UUID;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * Traduce el sobre v1 a IssueInvoice y valida estrictamente: tipo y versión exactos, UUID, fecha
 * con zona, clave igual a {@code sagaId}, importe entre cero y el máximo contractual con hasta dos
 * decimales y moneda de tres letras mayúsculas. Los campos adicionales se ignoran.
 */
final class BillingCommandMapper {
  private static final BigDecimal MAX = new BigDecimal("99999999999999999.99");
  private static final Pattern CURRENCY = Pattern.compile("^[A-Z]{3}$");

  private BillingCommandMapper() {}

  static IssueInvoiceCommand toCommand(
      @Nullable String key, @Nullable BillingCheckoutMessage message) {
    envelope(message);
    if (message == null) {
      throw reject("message");
    }
    UUID sagaId = message.sagaId();
    if (sagaId == null) {
      throw reject("sagaId");
    }
    UUID orderId = message.orderId();
    if (orderId == null) {
      throw reject("orderId");
    }
    if (key == null || !key.equals(sagaId.toString())) {
      throw reject("key");
    }
    return new IssueInvoiceCommand(
        sagaId, orderId, total(message.payload()), currency(message.payload()));
  }

  private static void envelope(@Nullable BillingCheckoutMessage message) {
    if (message == null) {
      throw reject("message");
    }
    if (message.eventId() == null) {
      throw reject("eventId");
    }
    if (!"IssueInvoice".equals(message.type())) {
      throw reject("type");
    }
    Integer version = message.version();
    if (version == null || version != 1) {
      throw reject("version");
    }
    requireInstant(message.occurredAt());
  }

  private static BigDecimal total(BillingCheckoutMessage.@Nullable Payload payload) {
    if (payload == null) {
      throw reject("total");
    }
    BigDecimal total = payload.total();
    if (total == null) {
      throw reject("total");
    }
    if (total.signum() < 0 || total.compareTo(MAX) > 0) {
      throw reject("total");
    }
    if (total.stripTrailingZeros().scale() > 2) {
      throw reject("total");
    }
    return total;
  }

  private static String currency(BillingCheckoutMessage.@Nullable Payload payload) {
    if (payload == null) {
      throw reject("currency");
    }
    String currency = payload.currency();
    if (currency == null || !CURRENCY.matcher(currency).matches()) {
      throw reject("currency");
    }
    return currency;
  }

  private static void requireInstant(@Nullable String occurredAt) {
    if (occurredAt == null) {
      throw reject("occurredAt");
    }
    try {
      OffsetDateTime.parse(occurredAt);
    } catch (DateTimeParseException invalid) {
      throw new BillingCommandRejectedException("occurredAt", invalid);
    }
  }

  private static BillingCommandRejectedException reject(String code) {
    return new BillingCommandRejectedException(code);
  }
}

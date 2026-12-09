package com.codeja.master_acdc.ordering.domain.checkout;

import com.codeja.master_acdc.ordering.domain.model.OrderLine;
import java.math.BigDecimal;
import java.util.Currency;
import java.util.List;
import java.util.UUID;

/** Comandos pendientes que el coordinador entrega al aplicar una entrada. */
public sealed interface CheckoutCommand
    permits CheckoutCommand.ReserveStock,
        CheckoutCommand.CapturePayment,
        CheckoutCommand.RefundPayment,
        CheckoutCommand.ReleaseStock,
        CheckoutCommand.IssueInvoice,
        CheckoutCommand.ConfirmOrder,
        CheckoutCommand.RejectOrder,
        CheckoutCommand.WarnInvoiceRetry,
        CheckoutCommand.AlertCompensationStuck {

  UUID sagaId();

  /** Reserva todas las líneas del pedido; es todo o nada. */
  record ReserveStock(UUID sagaId, UUID orderId, List<OrderLine> lines) implements CheckoutCommand {

    public ReserveStock {
      lines = List.copyOf(lines);
    }
  }

  /** Cobra el importe y moneda fijados al arrancar. */
  record CapturePayment(UUID sagaId, UUID orderId, BigDecimal total, Currency currency)
      implements CheckoutCommand {}

  /** Anula el cobro incierto con la misma identidad económica. */
  record RefundPayment(UUID sagaId, UUID orderId) implements CheckoutCommand {}

  /** Libera la reserva de forma idempotente. */
  record ReleaseStock(UUID sagaId, UUID orderId) implements CheckoutCommand {}

  /** Solicita la factura simulada con el importe y moneda fijados en la SAGA. */
  record IssueInvoice(UUID sagaId, UUID orderId, BigDecimal total, Currency currency)
      implements CheckoutCommand {}

  /** Confirma el pedido a PAID. */
  record ConfirmOrder(UUID sagaId, UUID orderId) implements CheckoutCommand {}

  /** Rechaza el pedido a REJECTED con el motivo original. */
  record RejectOrder(UUID sagaId, UUID orderId, CheckoutFailureReason reason)
      implements CheckoutCommand {}

  /** Pide intervención sobre el paso de compensación atascado. */
  record AlertCompensationStuck(UUID sagaId, CompensationStep step) implements CheckoutCommand {}

  /** Aviso local de reintentos de factura, sin contrato de transporte. */
  record WarnInvoiceRetry(UUID sagaId, UUID orderId) implements CheckoutCommand {}
}

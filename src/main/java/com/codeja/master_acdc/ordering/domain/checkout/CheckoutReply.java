package com.codeja.master_acdc.ordering.domain.checkout;

import java.util.UUID;

/** Respuestas que los participantes entregan al coordinador. */
public sealed interface CheckoutReply
    permits CheckoutReply.StockReserved,
        CheckoutReply.StockRejected,
        CheckoutReply.PaymentCaptured,
        CheckoutReply.PaymentDeclined,
        CheckoutReply.PaymentUnavailable,
        CheckoutReply.PaymentRefunded,
        CheckoutReply.StockReleased,
        CheckoutReply.InvoiceIssued {

  UUID sagaId();

  /** La reserva se aceptó por completo. */
  record StockReserved(UUID sagaId) implements CheckoutReply {}

  /** La reserva se rechazó; el motivo distingue insuficiencia de producto desconocido. */
  record StockRejected(UUID sagaId, CheckoutFailureReason reason) implements CheckoutReply {}

  /** El cobro se aceptó. */
  record PaymentCaptured(UUID sagaId) implements CheckoutReply {}

  /** El cobro se rechazó de forma definitiva. */
  record PaymentDeclined(UUID sagaId) implements CheckoutReply {}

  /** No se llamó a la pasarela: seguro que no se cobró y la reserva se libera sin devolución. */
  record PaymentUnavailable(UUID sagaId, CheckoutFailureReason reason) implements CheckoutReply {}

  /** La anulación del cobro se confirmó. */
  record PaymentRefunded(UUID sagaId) implements CheckoutReply {}

  /** La liberación de la reserva se confirmó. */
  record StockReleased(UUID sagaId) implements CheckoutReply {}

  /** La factura se emitió. */
  record InvoiceIssued(UUID sagaId) implements CheckoutReply {}
}

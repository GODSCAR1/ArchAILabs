package com.codeja.master_acdc.billing.domain.model;

import com.codeja.master_acdc.billing.domain.event.InvoiceEvent;
import com.codeja.master_acdc.billing.domain.event.InvoiceIssued;
import com.codeja.master_acdc.billing.domain.exception.InvalidInvoiceException;
import com.codeja.master_acdc.billing.domain.exception.InvoiceConflictException;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Factura simulada, no fiscal, de una compra. Su identidad es el {@code sagaId}: repetir el comando
 * con datos compatibles conserva factura, importe y fecha originales y responde de nuevo. Una
 * reutilización incompatible es un conflicto de integración, nunca un rechazo de negocio.
 */
public final class Invoice {
  private final UUID invoiceId;
  private final UUID sagaId;
  private final UUID orderId;
  private final BigDecimal total;
  private final String currency;
  private final Instant issuedAt;
  private final List<InvoiceEvent> events = new ArrayList<>();

  private Invoice(InvoiceSnapshot snapshot) {
    this.invoiceId = snapshot.invoiceId();
    this.sagaId = snapshot.sagaId();
    this.orderId = snapshot.orderId();
    this.total = snapshot.total();
    this.currency = snapshot.currency();
    this.issuedAt = snapshot.issuedAt();
  }

  /** Emite la factura simulada con la fecha de la primera recepción. */
  public static Invoice place(InvoiceIdentity identity, Instant issuedAt) {
    requireIssuedAt(issuedAt);
    Invoice invoice = new Invoice(snapshot(identity, issuedAt));
    invoice.emitReply();
    return invoice;
  }

  /** Reconstruye la factura desde persistencia, sin reglas de transición ni eventos pendientes. */
  public static Invoice restore(InvoiceSnapshot snapshot) {
    requireSnapshot(snapshot);
    if (!snapshot.invoiceId().equals(snapshot.sagaId())) {
      throw new InvalidInvoiceException("invoice id must derive from saga id");
    }
    return new Invoice(snapshot);
  }

  /**
   * Repite la respuesta de una factura existente si los datos de la compra son compatibles. El
   * importe se compara por valor, no por escala.
   */
  public void repeat(InvoiceIdentity identity) {
    if (!sagaId.equals(identity.sagaId())
        || !orderId.equals(identity.orderId())
        || total.compareTo(identity.total()) != 0
        || !currency.equals(identity.currency())) {
      throw new InvoiceConflictException(sagaId);
    }
    emitReply();
  }

  public UUID invoiceId() {
    return invoiceId;
  }

  public UUID sagaId() {
    return sagaId;
  }

  public UUID orderId() {
    return orderId;
  }

  public BigDecimal total() {
    return total;
  }

  public String currency() {
    return currency;
  }

  public Instant issuedAt() {
    return issuedAt;
  }

  /** Recoge los eventos producidos desde la última llamada. */
  public List<InvoiceEvent> pullEvents() {
    List<InvoiceEvent> pulled = List.copyOf(events);
    events.clear();
    return pulled;
  }

  private void emitReply() {
    events.add(new InvoiceIssued(invoiceId, sagaId, issuedAt));
  }

  private static InvoiceSnapshot snapshot(InvoiceIdentity identity, Instant issuedAt) {
    return new InvoiceSnapshot(
        identity.sagaId(),
        identity.sagaId(),
        identity.orderId(),
        identity.total(),
        identity.currency(),
        issuedAt);
  }

  private static void requireIssuedAt(Instant issuedAt) {
    if (issuedAt == null) {
      throw new InvalidInvoiceException("invoice issue date is required");
    }
  }

  private static void requireSnapshot(InvoiceSnapshot snapshot) {
    requireIssuedAt(snapshot.issuedAt());
    if (snapshot.invoiceId() == null
        || snapshot.sagaId() == null
        || snapshot.orderId() == null
        || snapshot.total() == null
        || snapshot.currency() == null) {
      throw new InvalidInvoiceException("stored invoice is incomplete");
    }
    if (snapshot.total().compareTo(BigDecimal.ZERO) < 0) {
      throw new InvalidInvoiceException("stored invoice total is negative");
    }
  }
}

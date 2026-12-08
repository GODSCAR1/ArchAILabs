package com.codeja.master_acdc.billing.application;

import com.codeja.master_acdc.billing.application.port.InvoiceDetail;
import com.codeja.master_acdc.billing.application.port.IssueInvoiceCommand;
import com.codeja.master_acdc.billing.application.port.IssueInvoiceUseCase;
import com.codeja.master_acdc.billing.domain.event.InvoiceEvent;
import com.codeja.master_acdc.billing.domain.exception.InvalidInvoiceException;
import com.codeja.master_acdc.billing.domain.model.Invoice;
import com.codeja.master_acdc.billing.domain.port.Invoices;
import com.codeja.master_acdc.billing.domain.port.PublishInvoiceEvents;
import java.time.Clock;
import java.util.List;
import java.util.Optional;

/**
 * Emisión simulada idempotente por {@code sagaId}. Cargar o emitir, guardar la respuesta y
 * publicarla solo dentro de la transacción que envuelve el adaptador de configuración.
 */
public final class IssueInvoiceService implements IssueInvoiceUseCase {

  private final Invoices invoices;
  private final PublishInvoiceEvents replies;
  private final Clock clock;

  public IssueInvoiceService(Invoices invoices, PublishInvoiceEvents replies, Clock clock) {
    this.invoices = invoices;
    this.replies = replies;
    this.clock = clock;
  }

  @Override
  public InvoiceDetail issue(IssueInvoiceCommand command) {
    Optional<Invoice> existing = invoices.findForUpdate(command.sagaId());
    Invoice invoice;
    if (existing.isPresent()) {
      invoice = existing.get();
      invoice.repeat(command.invoiceIdentity());
    } else {
      invoice = Invoice.place(command.invoiceIdentity(), clock.instant());
    }
    invoices.save(invoice);
    publish(invoice);
    return detail(invoice);
  }

  private void publish(Invoice invoice) {
    List<InvoiceEvent> events = invoice.pullEvents();
    if (events.isEmpty()) {
      throw new InvalidInvoiceException("an invoice command must produce a reply");
    }
    replies.publish(events);
  }

  private static InvoiceDetail detail(Invoice invoice) {
    return new InvoiceDetail(
        invoice.invoiceId(),
        invoice.sagaId(),
        invoice.orderId(),
        invoice.total(),
        invoice.currency(),
        invoice.issuedAt());
  }
}

package com.codeja.master_acdc.billing.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.codeja.master_acdc.billing.application.port.InvoiceDetail;
import com.codeja.master_acdc.billing.application.port.IssueInvoiceCommand;
import com.codeja.master_acdc.billing.domain.event.InvoiceEvent;
import com.codeja.master_acdc.billing.domain.event.InvoiceIssued;
import com.codeja.master_acdc.billing.domain.exception.InvoiceConflictException;
import com.codeja.master_acdc.billing.domain.model.Invoice;
import com.codeja.master_acdc.billing.domain.model.InvoiceSnapshot;
import com.codeja.master_acdc.billing.domain.port.Invoices;
import com.codeja.master_acdc.billing.domain.port.PublishInvoiceEvents;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class IssueInvoiceServiceTest {
  private static final UUID SAGA = UUID.fromString("11111111-1111-1111-1111-111111111111");
  private static final UUID ORDER = UUID.fromString("22222222-2222-2222-2222-222222222222");
  private static final Instant NOW = Instant.parse("2026-12-08T10:00:01Z");
  private static final Instant ORIGINAL = Instant.parse("2026-12-01T09:00:00Z");

  private final Invoices invoices = mock(Invoices.class);
  private final List<InvoiceEvent> published = new ArrayList<>();
  private final IssueInvoiceService service =
      new IssueInvoiceService(invoices, published::addAll, Clock.fixed(NOW, ZoneOffset.UTC));

  @Test
  @DisplayName("Emisión conserva los datos fijados")
  void should_issue_invoice_with_clock_date_when_none_exists() {
    when(invoices.findForUpdate(SAGA)).thenReturn(Optional.empty());

    InvoiceDetail detail = service.issue(command("25.30", "COP"));

    assertThat(detail.invoiceId()).isEqualTo(SAGA);
    assertThat(detail.orderId()).isEqualTo(ORDER);
    assertThat(detail.total()).isEqualByComparingTo("25.30");
    assertThat(detail.currency()).isEqualTo("COP");
    assertThat(detail.issuedAt()).isEqualTo(NOW);
    verify(invoices).save(any(Invoice.class));
    assertThat(published).containsExactly(new InvoiceIssued(SAGA, SAGA, NOW));
  }

  @Test
  @DisplayName("Duplicados conservan factura y fecha originales")
  void should_repeat_original_date_when_invoice_already_exists() {
    when(invoices.findForUpdate(SAGA)).thenReturn(Optional.of(existing()));

    InvoiceDetail detail = service.issue(command("25.3000", "COP"));

    assertThat(detail.issuedAt()).isEqualTo(ORIGINAL);
    assertThat(published).containsExactly(new InvoiceIssued(SAGA, SAGA, ORIGINAL));
    verify(invoices).save(any(Invoice.class));
  }

  @Test
  @DisplayName("Reutilización incompatible se conserva como anomalía")
  void should_conflict_when_existing_invoice_has_other_data() {
    when(invoices.findForUpdate(SAGA)).thenReturn(Optional.of(existing()));

    assertThatThrownBy(() -> service.issue(command("25.31", "COP")))
        .isInstanceOf(InvoiceConflictException.class);
    assertThat(published).isEmpty();
    verify(invoices, never()).save(any(Invoice.class));
  }

  @Test
  @DisplayName("Fallo de respuesta revierte la emisión")
  void should_propagate_failure_when_reply_cannot_be_stored() {
    when(invoices.findForUpdate(SAGA)).thenReturn(Optional.empty());
    PublishInvoiceEvents failing =
        events -> {
          throw new IllegalStateException("outbox unavailable");
        };
    IssueInvoiceService failingService =
        new IssueInvoiceService(invoices, failing, Clock.fixed(NOW, ZoneOffset.UTC));

    assertThatThrownBy(() -> failingService.issue(command("25.30", "COP")))
        .isInstanceOf(IllegalStateException.class);
  }

  private static Invoice existing() {
    return Invoice.restore(
        new InvoiceSnapshot(SAGA, SAGA, ORDER, new BigDecimal("25.30"), "COP", ORIGINAL));
  }

  private static IssueInvoiceCommand command(String total, String currency) {
    return new IssueInvoiceCommand(SAGA, ORDER, new BigDecimal(total), currency);
  }
}

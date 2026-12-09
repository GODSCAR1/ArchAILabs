package com.codeja.master_acdc.billing.domain.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.codeja.master_acdc.billing.domain.event.InvoiceEvent;
import com.codeja.master_acdc.billing.domain.event.InvoiceIssued;
import com.codeja.master_acdc.billing.domain.exception.InvalidInvoiceException;
import com.codeja.master_acdc.billing.domain.exception.InvoiceConflictException;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class InvoiceTest {
  private static final UUID SAGA = UUID.fromString("11111111-1111-1111-1111-111111111111");
  private static final UUID ORDER = UUID.fromString("22222222-2222-2222-2222-222222222222");
  private static final Instant ISSUED_AT = Instant.parse("2026-12-08T10:00:01Z");
  private static final InvoiceIdentity IDENTITY =
      new InvoiceIdentity(SAGA, ORDER, new BigDecimal("25.30"), "COP");

  @Test
  @DisplayName("Emisión conserva los datos fijados")
  void should_keep_fixed_data_when_invoice_is_issued() {
    Invoice invoice = Invoice.place(IDENTITY, ISSUED_AT);

    assertThat(invoice.invoiceId()).isEqualTo(SAGA);
    assertThat(invoice.sagaId()).isEqualTo(SAGA);
    assertThat(invoice.orderId()).isEqualTo(ORDER);
    assertThat(invoice.total()).isEqualByComparingTo("25.30");
    assertThat(invoice.currency()).isEqualTo("COP");
    assertThat(invoice.issuedAt()).isEqualTo(ISSUED_AT);
    assertThat(invoice.pullEvents()).containsExactly(new InvoiceIssued(SAGA, SAGA, ISSUED_AT));
  }

  @Test
  @DisplayName("Emisión conserva los datos fijados")
  void should_accept_contract_boundaries_when_invoice_is_issued() {
    for (String total : List.of("0", "25.3000", "99999999999999999.99")) {
      Invoice invoice =
          Invoice.place(new InvoiceIdentity(SAGA, ORDER, new BigDecimal(total), "COP"), ISSUED_AT);
      assertThat(invoice.total()).as(total).isEqualByComparingTo(total);
    }
  }

  @Test
  @DisplayName("Emisión conserva los datos fijados")
  void should_reject_out_of_contract_identity_when_invoice_is_created() {
    assertThatThrownBy(() -> new InvoiceIdentity(SAGA, ORDER, new BigDecimal("-1"), "COP"))
        .isInstanceOf(InvalidInvoiceException.class);
    assertThatThrownBy(() -> new InvoiceIdentity(SAGA, ORDER, new BigDecimal("25.301"), "COP"))
        .isInstanceOf(InvalidInvoiceException.class);
    assertThatThrownBy(
            () -> new InvoiceIdentity(SAGA, ORDER, new BigDecimal("100000000000000000"), "COP"))
        .isInstanceOf(InvalidInvoiceException.class);
    assertThatThrownBy(() -> new InvoiceIdentity(SAGA, ORDER, BigDecimal.ONE, "eur"))
        .isInstanceOf(InvalidInvoiceException.class);
    assertThatThrownBy(() -> new InvoiceIdentity(null, ORDER, BigDecimal.ONE, "COP"))
        .isInstanceOf(InvalidInvoiceException.class);
  }

  @Test
  @DisplayName("Duplicados conservan factura y fecha originales")
  void should_keep_original_invoice_and_date_when_command_is_repeated() {
    Invoice invoice = Invoice.place(IDENTITY, ISSUED_AT);
    invoice.pullEvents();
    InvoiceIdentity later = new InvoiceIdentity(SAGA, ORDER, new BigDecimal("25.3000"), "COP");

    invoice.repeat(later);

    assertThat(invoice.issuedAt()).isEqualTo(ISSUED_AT);
    assertThat(invoice.pullEvents()).containsExactly(new InvoiceIssued(SAGA, SAGA, ISSUED_AT));
    assertThat(invoice.pullEvents()).isEmpty();
  }

  @Test
  @DisplayName("Reutilización incompatible se conserva como anomalía")
  void should_conflict_when_identity_is_reused_with_different_data() {
    Invoice invoice = Invoice.place(IDENTITY, ISSUED_AT);
    invoice.pullEvents();

    assertThatThrownBy(
            () ->
                invoice.repeat(
                    new InvoiceIdentity(SAGA, UUID.randomUUID(), new BigDecimal("25.30"), "COP")))
        .isInstanceOf(InvoiceConflictException.class);
    assertThatThrownBy(
            () -> invoice.repeat(new InvoiceIdentity(SAGA, ORDER, new BigDecimal("25.31"), "COP")))
        .isInstanceOf(InvoiceConflictException.class);
    assertThatThrownBy(
            () -> invoice.repeat(new InvoiceIdentity(SAGA, ORDER, new BigDecimal("25.30"), "EUR")))
        .isInstanceOf(InvoiceConflictException.class);
    assertThat(invoice.pullEvents()).isEmpty();
  }

  @Test
  @DisplayName("Restauración no reemite eventos pendientes")
  void should_have_no_pending_events_when_invoice_is_restored() {
    Invoice invoice =
        Invoice.restore(
            new InvoiceSnapshot(SAGA, SAGA, ORDER, new BigDecimal("25.30"), "COP", ISSUED_AT));

    assertThat(invoice.pullEvents()).isEmpty();
    assertThat(invoice.issuedAt()).isEqualTo(ISSUED_AT);
  }

  @Test
  @DisplayName("Restauración rechaza una identidad incoherente")
  void should_reject_incoherent_snapshot_when_invoice_is_restored() {
    assertThatThrownBy(
            () ->
                Invoice.restore(
                    new InvoiceSnapshot(
                        UUID.randomUUID(), SAGA, ORDER, new BigDecimal("25.30"), "COP", ISSUED_AT)))
        .isInstanceOf(InvalidInvoiceException.class);
  }

  @Test
  @DisplayName("Eventos retirados quedan en una copia inmutable")
  void should_keep_pulled_events_immutable_when_more_events_are_emitted() {
    Invoice invoice = Invoice.place(IDENTITY, ISSUED_AT);
    List<InvoiceEvent> first = invoice.pullEvents();

    invoice.repeat(IDENTITY);

    assertThat(first).hasSize(1);
    assertThat(invoice.pullEvents()).containsExactly(new InvoiceIssued(SAGA, SAGA, ISSUED_AT));
    assertThat(invoice.pullEvents()).isEmpty();
  }
}

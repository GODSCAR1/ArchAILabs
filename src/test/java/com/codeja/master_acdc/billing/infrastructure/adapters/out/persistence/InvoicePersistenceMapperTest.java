package com.codeja.master_acdc.billing.infrastructure.adapters.out.persistence;

import static org.assertj.core.api.Assertions.assertThat;

import com.codeja.master_acdc.billing.domain.model.Invoice;
import com.codeja.master_acdc.billing.domain.model.InvoiceIdentity;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class InvoicePersistenceMapperTest {
  private static final UUID SAGA = UUID.fromString("11111111-1111-1111-1111-111111111111");
  private static final UUID ORDER = UUID.fromString("22222222-2222-2222-2222-222222222222");
  private static final Instant ISSUED_AT = Instant.parse("2026-12-08T10:00:01Z");

  @Test
  @DisplayName("Ida y vuelta conserva identidad e importe")
  void should_keep_identity_and_amount_when_row_roundtrips() {
    Invoice invoice =
        Invoice.place(
            new InvoiceIdentity(SAGA, ORDER, new BigDecimal("25.3000"), "COP"), ISSUED_AT);

    Invoice restored = InvoicePersistenceMapper.toDomain(InvoicePersistenceMapper.toRow(invoice));

    assertThat(restored.invoiceId()).isEqualTo(SAGA);
    assertThat(restored.sagaId()).isEqualTo(SAGA);
    assertThat(restored.orderId()).isEqualTo(ORDER);
    assertThat(restored.total()).isEqualByComparingTo("25.30");
    assertThat(restored.currency()).isEqualTo("COP");
    assertThat(restored.issuedAt()).isEqualTo(ISSUED_AT);
    assertThat(restored.pullEvents()).isEmpty();
  }

  @Test
  @DisplayName("Ida y vuelta admite importe cero y el máximo contractual")
  void should_keep_boundary_amounts_when_row_roundtrips() {
    for (String total : java.util.List.of("0", "99999999999999999.99")) {
      Invoice invoice =
          Invoice.place(new InvoiceIdentity(SAGA, ORDER, new BigDecimal(total), "EUR"), ISSUED_AT);
      Invoice restored = InvoicePersistenceMapper.toDomain(InvoicePersistenceMapper.toRow(invoice));
      assertThat(restored.total()).as(total).isEqualByComparingTo(total);
    }
  }
}

package com.codeja.master_acdc.ordering.infrastructure.adapters.out.readmodel;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.codeja.master_acdc.ordering.domain.model.OrderSummary;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class OrderReadModelMongoMapperTest {
  @Test
  void should_preserve_metrics_and_null_name_when_mapping_summary() {
    UUID id = UUID.randomUUID();
    assertThat(OrderReadModelMongoMapper.summary(summary(id, 2, 5)))
        .isEqualTo(new OrderSummary(id, null, 2, 5));
    assertThat(OrderReadModelMongoMapper.summary(summary(id, 0, 0)))
        .isEqualTo(new OrderSummary(id, null, 0, 0));
    assertThatThrownBy(() -> OrderReadModelMongoMapper.summary(summary(id, Long.MAX_VALUE, 1)))
        .isInstanceOf(ArithmeticException.class);
  }

  @Test
  void should_expose_rejection_reason_when_status_is_rejected_and_version_matches() {
    var document =
        new OrderDetailDocument(
            UUID.randomUUID(),
            UUID.randomUUID(),
            "Ana",
            null,
            List.of(new OrderDetailDocument.Line(UUID.randomUUID(), 1, "Producto")),
            com.codeja.master_acdc.ordering.domain.model.OrderStatus.REJECTED,
            2,
            List.of(),
            false,
            true,
            new OrderDetailDocument.Rejection("INSUFFICIENT_STOCK", 2));
    assertThat(OrderReadModelMongoMapper.detail(document).metadata().rejectionReason())
        .contains("INSUFFICIENT_STOCK");
  }

  @Test
  void should_hide_rejection_reason_when_status_or_version_does_not_match() {
    assertThat(reasonFor(com.codeja.master_acdc.ordering.domain.model.OrderStatus.PAID, 2, 2))
        .isEmpty();
    assertThat(reasonFor(com.codeja.master_acdc.ordering.domain.model.OrderStatus.REJECTED, 2, 3))
        .isEmpty();
    assertThat(reasonFor(com.codeja.master_acdc.ordering.domain.model.OrderStatus.REJECTED, 2, 1))
        .isEmpty();
  }

  private static java.util.Optional<String> reasonFor(
      com.codeja.master_acdc.ordering.domain.model.OrderStatus status,
      int version,
      int rejectionVersion) {
    var document =
        new OrderDetailDocument(
            UUID.randomUUID(),
            UUID.randomUUID(),
            "Ana",
            null,
            List.of(new OrderDetailDocument.Line(UUID.randomUUID(), 1, "Producto")),
            status,
            version,
            List.of(),
            false,
            true,
            new OrderDetailDocument.Rejection("PAYMENT_DECLINED", rejectionVersion));
    return OrderReadModelMongoMapper.detail(document).metadata().rejectionReason();
  }

  private OrderSummaryDocument summary(UUID id, long lines, long units) {
    return new OrderSummaryDocument(id, null, null, lines, units, null, null, 1, true);
  }

  @Test
  void should_derive_availability_from_snapshot_when_names_are_complete_partial_or_imported() {
    for (boolean imported : List.of(false, true)) {
      for (String name : new String[] {"Capturado", null}) {
        var doc =
            new OrderDetailDocument(
                UUID.randomUUID(),
                UUID.randomUUID(),
                "Ana",
                null,
                List.of(new OrderDetailDocument.Line(UUID.randomUUID(), 2, name)),
                null,
                1,
                List.of(),
                imported,
                true,
                null);
        var detail = OrderReadModelMongoMapper.detail(doc);
        assertThat(detail.metadata().catalogAvailable()).isEqualTo(!imported && name != null);
        assertThat(detail.lines().getFirst().productName()).isEqualTo(name);
        assertThat(detail.lines().getFirst().quantity()).isEqualTo(2);
      }
    }
  }
}

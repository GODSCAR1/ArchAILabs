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
                true);
        var detail = OrderReadModelMongoMapper.detail(doc);
        assertThat(detail.catalogAvailable()).isEqualTo(!imported && name != null);
        assertThat(detail.lines().getFirst().productName()).isEqualTo(name);
        assertThat(detail.lines().getFirst().quantity()).isEqualTo(2);
      }
    }
  }
}

package com.codeja.master_acdc.catalog.domain.model;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.codeja.master_acdc.catalog.domain.model.ProjectOrderEventCommand.Line;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class ProjectOrderEventCommandTest {

  @Test
  void should_reject_line_when_product_is_missing() {
    assertThatThrownBy(() -> new Line(null, 1)).isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void should_reject_line_when_quantity_is_not_positive() {
    UUID productId = UUID.randomUUID();
    assertThatThrownBy(() -> new Line(productId, 0)).isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new Line(productId, -2)).isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void should_reject_command_when_a_required_field_is_missing() {
    UUID eventId = UUID.randomUUID();
    Instant occurredAt = Instant.parse("2026-12-03T10:15:30Z");
    List<Line> lines = List.of(new Line(UUID.randomUUID(), 1));

    assertThatThrownBy(() -> new ProjectOrderEventCommand(null, eventId, occurredAt, lines))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(
            () ->
                new ProjectOrderEventCommand(
                    ProjectOrderEventCommand.SalesAction.RESERVE, null, occurredAt, lines))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(
            () ->
                new ProjectOrderEventCommand(
                    ProjectOrderEventCommand.SalesAction.RESERVE, eventId, null, lines))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void should_reject_product_sales_when_a_required_field_is_missing() {
    UUID productId = UUID.randomUUID();
    Instant lastOrderAt = Instant.parse("2026-12-03T10:15:30Z");

    assertThatThrownBy(() -> new ProductSales(null, 0, 0, lastOrderAt))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new ProductSales(productId, 0, 0, null))
        .isInstanceOf(IllegalArgumentException.class);
  }
}

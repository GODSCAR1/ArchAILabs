package com.codeja.master_acdc.catalog.application;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import com.codeja.master_acdc.catalog.domain.model.ProjectOrderEventCommand;
import com.codeja.master_acdc.catalog.domain.model.ProjectOrderEventCommand.Line;
import com.codeja.master_acdc.catalog.domain.model.ProjectOrderEventCommand.SalesAction;
import com.codeja.master_acdc.catalog.domain.port.ProductSalesView;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class ProjectOrderEventServiceTest {
  private static final Instant OCCURRED_AT = Instant.parse("2026-12-03T10:15:30Z");
  private static final UUID EVENT_ID = UUID.randomUUID();
  private static final UUID FIRST_PRODUCT = UUID.randomUUID();
  private static final UUID SECOND_PRODUCT = UUID.randomUUID();

  private final ProductSalesView view = mock(ProductSalesView.class);

  @Test
  void should_record_reservation_for_each_line_when_action_is_reserve() {
    project(SalesAction.RESERVE);

    verify(view).recordReservation(FIRST_PRODUCT, 2, EVENT_ID, OCCURRED_AT);
    verify(view).recordReservation(SECOND_PRODUCT, 1, EVENT_ID, OCCURRED_AT);
  }

  @Test
  void should_record_sale_for_each_line_when_action_is_sell() {
    project(SalesAction.SELL);

    verify(view).recordSale(FIRST_PRODUCT, 2, EVENT_ID, OCCURRED_AT);
    verify(view).recordSale(SECOND_PRODUCT, 1, EVENT_ID, OCCURRED_AT);
  }

  @Test
  void should_release_reservation_for_each_line_when_action_is_release() {
    project(SalesAction.RELEASE);

    verify(view).releaseReservation(FIRST_PRODUCT, 2, EVENT_ID, OCCURRED_AT);
    verify(view).releaseReservation(SECOND_PRODUCT, 1, EVENT_ID, OCCURRED_AT);
  }

  @Test
  void should_revert_sale_for_each_line_when_action_is_revert() {
    project(SalesAction.REVERT);

    verify(view).revertSale(FIRST_PRODUCT, 2, EVENT_ID, OCCURRED_AT);
    verify(view).revertSale(SECOND_PRODUCT, 1, EVENT_ID, OCCURRED_AT);
  }

  private void project(SalesAction action) {
    new ProjectOrderEventService(view)
        .project(
            new ProjectOrderEventCommand(
                action,
                EVENT_ID,
                OCCURRED_AT,
                List.of(new Line(FIRST_PRODUCT, 2), new Line(SECOND_PRODUCT, 1))));
  }
}

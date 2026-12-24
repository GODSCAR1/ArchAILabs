package com.codeja.master_acdc.inventory.infrastructure.adapters.in.web;

import static org.assertj.core.api.Assertions.assertThat;

import com.codeja.master_acdc.inventory.domain.model.ProductReservation;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class StockReservationResponseTest {

  private static final UUID PRODUCT_ID = UUID.fromString("11111111-1111-1111-1111-111111111111");

  @Test
  void should_build_response_from_product_reservation_when_reservation_is_successful() {
    StockReservationResponse response =
        StockReservationResponse.from(new ProductReservation(PRODUCT_ID, 3, 7));

    assertThat(response).isEqualTo(new StockReservationResponse(PRODUCT_ID, 3, 7));
  }
}

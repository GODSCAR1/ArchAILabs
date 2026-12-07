package com.codeja.master_acdc.ordering;

import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class CheckoutHttpPricingIT extends CheckoutHttpSupport {
  @ParameterizedTest
  @CsvSource({"9,900.00", "10,900.00"})
  void should_keep_volume_discount_boundary_when_amount_is_fixed(int quantity, String total)
      throws Exception {
    var id = accepted(quantity);
    assertThat(
            jdbc.queryForObject(
                "select total from checkout_saga where id = ?", BigDecimal.class, id))
        .isEqualByComparingTo(total);
    assertThat(
            jdbc.queryForObject(
                "select currency from checkout_saga where id = ?", String.class, id))
        .isEqualTo("COP");
    assertNoAuthorizations();
  }

  @Test
  @DisplayName("El precio queda fijado al crear aunque cambie antes del cobro")
  void should_capture_fixed_amount_when_catalog_price_changes_after_creation() throws Exception {
    price(250);
    var id = accepted(2);
    price(900);

    settleCheckout();
    assertThat(sagaState(id)).isEqualTo("CAPTURING_PAYMENT");
    var capture =
        JSON.readTree(kafkaClient().commands(CheckoutKafka.PAYMENTS_COMMANDS, id, 1).getFirst());
    assertThat(capture.path("payload").path("total").decimalValue()).isEqualByComparingTo("500.00");
    assertThat(capture.path("payload").path("currency").asText()).isEqualTo("COP");
    sendReply(CheckoutKafka.paymentCaptured(id), id);
    settleCheckout();

    assertThat(orderStatus(id)).isEqualTo("PAID");
    assertThat(available(product)).isEqualTo(8);
    assertThat(
            jdbc.queryForObject(
                "select payment_amount from orders where id = ?", BigDecimal.class, id))
        .isNull();
    wiremock()
        .verifyThat(
            1,
            getRequestedFor(urlPathEqualTo("/internal/catalog/prices"))
                .withHeader("Authorization", equalTo("Bearer " + bearer)));
    assertNoAuthorizations();
  }
}

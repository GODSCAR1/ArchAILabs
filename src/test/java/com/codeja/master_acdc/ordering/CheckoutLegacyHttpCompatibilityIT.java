package com.codeja.master_acdc.ordering;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class CheckoutLegacyHttpCompatibilityIT extends OrderEventSupport {
  private static final JsonMapper JSON = JsonMapper.builder().build();

  @Test
  @DisplayName("Creación HTTP sigue reservando sin iniciar SAGA")
  void should_reserve_without_saga_when_order_is_created_over_http() throws Exception {
    createRequest().andExpect(status().isCreated()).andExpect(header().exists("ETag"));

    assertThat(stock()).isEqualTo(8);
    assertThat(sagaCount()).isZero();
    assertThat(commandCount()).isZero();
  }

  @Test
  @DisplayName("Confirmación HTTP conserva la autorización anterior")
  void should_authorize_without_saga_when_order_is_confirmed_over_http() throws Exception {
    UUID id = create();

    command(id, "confirmation").andExpect(status().isOk()).andExpect(header().exists("ETag"));

    assertThat(jdbc.queryForObject("select status from orders where id = ?", String.class, id))
        .isEqualTo("PAID");
    assertThat(stock()).isEqualTo(8);
    assertThat(sagaCount()).isZero();
    assertThat(commandCount()).isZero();
  }

  @Test
  @DisplayName("Confirmación HTTP conserva origen PAYING")
  void should_keep_paying_origin_when_order_is_confirmed_over_http() throws Exception {
    UUID id = create();
    command(id, "confirmation").andExpect(status().isOk());

    var message =
        JSON.readTree(
            jdbc.queryForObject(
                """
                select message::text from outbox_event
                where aggregate_id = ? and event_type = 'order.confirmed.v1'
                """,
                String.class,
                id));
    assertThat(message.path("payload").path("fromStatus").asText()).isEqualTo("PAYING");
    assertThat(message.path("payload").path("toStatus").asText()).isEqualTo("PAID");
    assertThat(message.path("payload").path("fixedAmount").decimalValue())
        .isEqualByComparingTo("200.00");
  }

  private int sagaCount() {
    return jdbc.queryForObject("select count(*) from checkout_saga", Integer.class);
  }

  private int commandCount() {
    return jdbc.queryForObject("select count(*) from checkout_command_outbox", Integer.class);
  }
}

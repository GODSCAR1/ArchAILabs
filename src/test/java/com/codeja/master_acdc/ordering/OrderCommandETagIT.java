package com.codeja.master_acdc.ordering;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MvcResult;

class OrderCommandETagIT extends OrderEventSupport {
  @Test
  @DisplayName("ETag coincide con la versión del último evento de cada comando")
  void should_return_committed_final_version_when_commands_succeed() throws Exception {
    var creation = createRequest().andExpect(status().isCreated()).andReturn();
    UUID id = id(creation);
    assertTag(creation, id, 1);
    assertTag(command(id, "confirmation").andExpect(status().isOk()).andReturn(), id, 3);
    assertTag(command(id, "refund").andExpect(status().isOk()).andReturn(), id, 4);
    UUID cancelled = create();
    assertTag(
        command(cancelled, "cancellation").andExpect(status().isOk()).andReturn(), cancelled, 2);
  }

  @Test
  void should_return_version_five_when_confirmation_follows_failed_attempt() throws Exception {
    UUID id = create();
    paymentFailure(402);
    command(id, "confirmation").andExpect(status().isPaymentRequired());
    authorized();
    assertTag(command(id, "confirmation").andExpect(status().isOk()).andReturn(), id, 5);
  }

  private void assertTag(MvcResult result, UUID id, int version) throws Exception {
    assertThat(result.getResponse().getHeader("ETag")).isEqualTo("\"" + version + "\"");
    assertThat(history(id).getLast().version()).isEqualTo(version);
    var body = JSON.readTree(result.getResponse().getContentAsString());
    assertThat(body.propertyNames()).containsExactlyInAnyOrder("id", "status", "lines");
    assertThat(body.path("lines").get(0).propertyNames())
        .containsExactlyInAnyOrder("productId", "quantity");
  }
}

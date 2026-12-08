package com.codeja.master_acdc.ordering.infrastructure.adapters.in.web;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.codeja.master_acdc.IntegrationTest;
import com.codeja.master_acdc.OrderBearer;
import com.codeja.master_acdc.identity.domain.port.AccessTokenIssuer;
import com.codeja.master_acdc.ordering.application.PrepareOrderService;
import com.codeja.master_acdc.ordering.application.port.CancelOrderUseCase;
import com.codeja.master_acdc.ordering.application.port.CreateOrderUseCase;
import com.codeja.master_acdc.ordering.application.port.PlaceOrderCommand;
import com.codeja.master_acdc.ordering.application.port.PlacePreparedOrderUseCase;
import com.codeja.master_acdc.ordering.domain.port.FindCustomerName;
import com.codeja.master_acdc.ordering.domain.port.FindProductNames;
import com.codeja.master_acdc.ordering.domain.port.OrderAmountCalculator;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.databind.json.JsonMapper;

class OrderPreparationTransactionBoundaryIT extends IntegrationTest {
  private static final JsonMapper JSON = JsonMapper.builder().build();

  @Autowired private JdbcTemplate jdbc;
  @Autowired private AccessTokenIssuer issuer;
  @Autowired private JwtDecoder decoder;
  @Autowired private PlacePreparedOrderUseCase placement;
  @Autowired private FindProductNames products;
  @Autowired private FindCustomerName customers;
  @Autowired private OrderAmountCalculator amounts;
  @Autowired private Clock clock;
  private final UUID customer = UUID.randomUUID();
  private final UUID product = UUID.randomUUID();
  private final List<String> calls = new ArrayList<>();

  @BeforeEach
  void prepare_fixtures() {
    String bearer = OrderBearer.issue(jdbc, issuer, customer, "CUSTOMER");
    SecurityContextHolder.getContext()
        .setAuthentication(new JwtAuthenticationToken(decoder.decode(bearer), List.of()));
    jdbc.update("insert into stock (product_id, available) values (?, 10)", product);
    wiremock()
        .register(
            get(urlPathEqualTo("/internal/catalog/prices"))
                .willReturn(
                    aResponse()
                        .withStatus(200)
                        .withHeader("Content-Type", "application/json")
                        .withBody(
                            "[{\"id\":\"" + product + "\",\"sku\":\"SKU\",\"amount\":100}]")));
    wiremock()
        .register(
            get(urlPathEqualTo("/internal/catalog/products"))
                .willReturn(
                    aResponse()
                        .withStatus(200)
                        .withHeader("Content-Type", "application/json")
                        .withBody(
                            "[{\"id\":\""
                                + product
                                + "\",\"sku\":\"SKU\",\"name\":\"Producto\"}]")));
  }

  @AfterEach
  void clearAuthentication() {
    SecurityContextHolder.clearContext();
  }

  @Test
  @DisplayName("Precios y nombres se consultan antes de la transacción de creación")
  void should_call_remotes_outside_transaction_when_preparing_creation() throws Exception {
    var mvc =
        MockMvcBuilders.standaloneSetup(
                new OrderCommandController(checkedCreation(), noCancellation()))
            .build();

    var response =
        mvc.perform(
                post("/api/orders")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{\"lines\":[{\"productId\":\"" + product + "\",\"quantity\":2}]}"))
            .andExpect(status().isAccepted())
            .andExpect(header().string("ETag", "\"1\""))
            .andExpect(jsonPath("$.status").value("PENDING"))
            .andExpect(jsonPath("$.customerId").doesNotExist())
            .andReturn()
            .getResponse();
    UUID id = UUID.fromString(JSON.readTree(response.getContentAsString()).path("id").asText());
    assertThat(response.getHeader("Location")).isEqualTo("/api/orders/" + id);

    assertThat(calls).containsExactly("prices", "names", "customer", "save");
    assertCommittedTogether();
    wiremock().verifyThat(0, postRequestedFor(urlEqualTo("/authorizations")));
  }

  private CreateOrderUseCase checkedCreation() {
    FindProductNames checkedProducts =
        ids -> {
          assertNoTransaction();
          calls.add("names");
          return products.findByIds(ids);
        };
    FindCustomerName checkedCustomers =
        id -> {
          assertNoTransaction();
          calls.add("customer");
          return customers.findById(id);
        };
    OrderAmountCalculator checkedAmounts =
        lines -> {
          assertNoTransaction();
          calls.add("prices");
          return amounts.calculate(lines);
        };
    doAnswer(
            call -> {
              assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isTrue();
              calls.add("save");
              return call.callRealMethod();
            })
        .when(spiedOrders)
        .save(any());
    return command ->
        new PrepareOrderService(placement, checkedProducts, checkedCustomers, clock, checkedAmounts)
            .create(new PlaceOrderCommand(customer, command.lines()));
  }

  private void assertCommittedTogether() {
    assertThat(jdbc.queryForObject("select count(*) from orders", Integer.class)).isEqualTo(1);
    assertThat(jdbc.queryForList("select event_type from outbox_event order by id", String.class))
        .containsExactly("order.placed.v1", "order.checkout-progressed.v2");
    assertThat(jdbc.queryForObject("select count(*) from checkout_saga", Integer.class))
        .isEqualTo(1);
    assertThat(jdbc.queryForObject("select count(*) from checkout_command_outbox", Integer.class))
        .isEqualTo(1);
    assertThat(
            jdbc.queryForObject(
                "select available from stock where product_id = ?", Integer.class, product))
        .isEqualTo(10);
  }

  private static void assertNoTransaction() {
    assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
  }

  private static CancelOrderUseCase noCancellation() {
    return command -> {
      throw new UnsupportedOperationException("cancellation is not under test");
    };
  }
}

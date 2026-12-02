package com.codeja.master_acdc.ordering.infrastructure.adapters.in.web;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.codeja.master_acdc.IntegrationTest;
import com.codeja.master_acdc.OrderBearer;
import com.codeja.master_acdc.identity.domain.port.AccessTokenIssuer;
import com.codeja.master_acdc.ordering.application.port.OrderPaymentPhasesUseCase;
import com.codeja.master_acdc.ordering.domain.port.OrderPayments;
import com.codeja.master_acdc.ordering.domain.port.OrderRepository;
import com.codeja.master_acdc.ordering.domain.port.PaymentGateway;
import com.codeja.master_acdc.ordering.infrastructure.adapters.out.catalog.CatalogClient;
import com.codeja.master_acdc.ordering.infrastructure.config.ConfirmationConfiguration;
import com.codeja.master_acdc.ordering.infrastructure.config.OrderingConfiguration;
import java.time.Clock;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.support.TransactionSynchronizationManager;

class ConfirmationTransactionBoundaryIT extends IntegrationTest {
  @Autowired private JdbcTemplate jdbc;
  @Autowired private AccessTokenIssuer issuer;
  @Autowired private JwtDecoder decoder;
  @Autowired private OrderRepository orders;
  @Autowired private OrderPayments payments;
  @Autowired private PaymentGateway gateway;
  @Autowired private CatalogClient catalog;
  @Autowired private OrderActorResolver actor;
  @Autowired private Clock clock;
  @Autowired private OrderPaymentPhasesUseCase phases;
  private final UUID order = UUID.randomUUID();
  private final UUID product = UUID.randomUUID();

  @AfterEach
  void clearAuthentication() {
    SecurityContextHolder.clearContext();
    jdbc.update("delete from order_confirmation_outbox where order_id = ?", order);
    jdbc.update("delete from order_lines where order_id = ?", order);
    jdbc.update("delete from orders where id = ?", order);
    jdbc.update("delete from stock where product_id = ?", product);
  }

  @Test
  @DisplayName("Confirmación libera transacciones antes de solicitar precios y pago")
  void should_call_remote_services_outside_transaction_when_confirming() throws Exception {
    prepare(order, product);
    stubRemotes(product);
    AtomicBoolean priceChecked = new AtomicBoolean();
    AtomicBoolean paymentChecked = new AtomicBoolean();
    CatalogClient checkedCatalog =
        ids -> {
          assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
          priceChecked.set(true);
          return catalog.prices(ids);
        };
    PaymentGateway checkedGateway =
        (id, attempt) -> {
          assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
          paymentChecked.set(true);
          return gateway.authorize(id, attempt);
        };
    var amounts = new OrderingConfiguration().orderAmountCalculator(checkedCatalog, clock);
    var useCase =
        new ConfirmationConfiguration()
            .confirmOrderUseCase(
                new ConfirmationConfiguration()
                    .confirmOrderService(orders, payments, amounts, checkedGateway, phases),
                actor);
    var mvc = MockMvcBuilders.standaloneSetup(new OrderConfirmationController(useCase)).build();
    mvc.perform(post("/api/orders/{id}/confirmation", order))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.status").value("PAID"));
    assertThat(priceChecked).isTrue();
    assertThat(paymentChecked).isTrue();
    assertThat(
            jdbc.queryForObject(
                "select available from stock where product_id = ?", Integer.class, product))
        .isEqualTo(8);
    wiremock().verifyThat(1, getRequestedFor(urlPathEqualTo("/internal/catalog/prices")));
    wiremock().verifyThat(1, postRequestedFor(urlEqualTo("/authorizations")));
  }

  private void prepare(UUID order, UUID product) {
    UUID customer = UUID.randomUUID();
    String bearer = OrderBearer.issue(jdbc, issuer, customer, "CUSTOMER");
    SecurityContextHolder.getContext()
        .setAuthentication(new JwtAuthenticationToken(decoder.decode(bearer), List.of()));
    jdbc.update(
        "insert into orders (id, customer_id, status) values (?, ?, 'PENDING')", order, customer);
    jdbc.update(
        "insert into order_lines (order_id, product_id, quantity) values (?, ?, 2)",
        order,
        product);
    jdbc.update("insert into stock (product_id, available) values (?, 8)", product);
  }

  private void stubRemotes(UUID product) {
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
            com.github.tomakehurst.wiremock.client.WireMock.post(urlEqualTo("/authorizations"))
                .willReturn(
                    aResponse()
                        .withStatus(200)
                        .withHeader("Content-Type", "application/json")
                        .withBody("{\"status\":\"AUTHORIZED\"}")));
  }
}

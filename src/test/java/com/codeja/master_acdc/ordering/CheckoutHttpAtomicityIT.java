package com.codeja.master_acdc.ordering;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;

import com.github.tomakehurst.wiremock.http.Fault;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.dao.DataAccessResourceFailureException;

class CheckoutHttpAtomicityIT extends CheckoutHttpSupport {
  @LocalServerPort private int port;

  @Test
  @DisplayName("Inicio durable solicita una reserva")
  void should_commit_order_event_saga_and_command_when_creation_is_accepted() throws Exception {
    var id = accepted(2);
    var snapshot = purchaseSnapshot();
    assertThat(snapshot.orders()).hasSize(1);
    assertThat(snapshot.lines()).hasSize(1);
    assertThat(snapshot.events())
        .extracting(event -> event.get("event_type"))
        .containsExactlyInAnyOrder("order.placed.v1", "order.checkout-progressed.v2");
    assertThat(snapshot.checkout().sagas()).hasSize(1);
    assertThat(snapshot.checkout().commands()).hasSize(1);
    assertThat(sagaState(id)).isEqualTo("RESERVING_STOCK");
    assertThat(commands(CheckoutKafka.INVENTORY_COMMANDS, id)).isEqualTo(1);
    assertThat(commands(CheckoutKafka.PAYMENTS_COMMANDS, id)).isZero();
    assertNoAuthorizations();
  }

  @Test
  @DisplayName("Fallo al iniciar SAGA revierte la creación HTTP")
  void should_rollback_all_writes_when_saga_storage_fails() {
    doAnswer(
            call -> {
              call.callRealMethod();
              throw storageFailure();
            })
        .when(spiedCheckoutSagas)
        .save(any(), eq(0));
    assertCreationRollsBack();
  }

  @Test
  @DisplayName("Fallo al encolar reserva revierte la creación HTTP")
  void should_rollback_all_writes_when_command_storage_fails() {
    doAnswer(
            call -> {
              call.callRealMethod();
              throw storageFailure();
            })
        .when(spiedCheckoutCommands)
        .enqueue(any());
    assertCreationRollsBack();
  }

  @ParameterizedTest
  @ValueSource(strings = {"order", "event"})
  void should_rollback_all_writes_when_order_or_event_storage_fails(String storage) {
    var failure =
        doAnswer(
            call -> {
              call.callRealMethod();
              throw storageFailure();
            });
    if ("order".equals(storage)) {
      failure.when(spiedOrders).save(any());
    } else {
      failure.when(spiedOrderEvents).publish(any());
    }
    assertCreationRollsBack();
  }

  @Test
  void should_return_http_500_when_saga_storage_fails() throws Exception {
    doAnswer(
            call -> {
              throw storageFailure();
            })
        .when(spiedCheckoutSagas)
        .save(any(), eq(0));
    var before = purchaseSnapshot();
    var request =
        HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/orders"))
            .header("Authorization", "Bearer " + bearer)
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(body(2)))
            .build();
    var response = HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofString());
    assertThat(response.statusCode()).isEqualTo(500);
    if (!response.body().isBlank() && JSON.readTree(response.body()).has("type")) {
      assertThat(JSON.readTree(response.body()).path("type").asText()).isEqualTo("about:blank");
    }
    before.assertSame(purchaseSnapshot());
    assertNoAuthorizations();
  }

  @Test
  @DisplayName("Pagos indisponible no impide aceptar la compra")
  void should_accept_without_payment_http_when_payments_are_unavailable() throws Exception {
    wiremock()
        .register(
            com.github.tomakehurst.wiremock.client.WireMock.post(urlEqualTo("/authorizations"))
                .willReturn(aResponse().withFault(Fault.CONNECTION_RESET_BY_PEER)));
    var id = accepted(2);
    assertThat(sagaState(id)).isEqualTo("RESERVING_STOCK");
    assertNoAuthorizations();
  }

  private void assertCreationRollsBack() {
    var before = purchaseSnapshot();
    assertThatThrownBy(() -> place(2))
        .hasRootCauseInstanceOf(DataAccessResourceFailureException.class);
    before.assertSame(purchaseSnapshot());
    assertNoAuthorizations();
  }

  private static DataAccessResourceFailureException storageFailure() {
    return new DataAccessResourceFailureException("checkout storage failed");
  }
}

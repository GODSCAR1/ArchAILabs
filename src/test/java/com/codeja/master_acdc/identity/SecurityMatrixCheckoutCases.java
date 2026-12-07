package com.codeja.master_acdc.identity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * Lab S22 (change 4b): matriz de la ruta de confirmación retirada y de la cancelación de compras
 * orquestadas. Separada de {@link SecurityMatrixSupport} para que ninguna clase de la matriz sea
 * una God Class; comparte sus fixtures y su snapshot. Guardián (scripts/protected-tests.txt).
 */
abstract class SecurityMatrixCheckoutCases extends SecurityMatrixSupport {
  static Stream<Arguments> retiredConfirmationMatrix() {
    return Stream.of(
        Arguments.of("Anónimo", false, 401),
        Arguments.of("CUSTOMER", false, 404),
        Arguments.of("CUSTOMER", true, 404),
        Arguments.of("CATALOG_MANAGER", false, 404),
        Arguments.of("SUPPORT", false, 404),
        Arguments.of("ADMIN", false, 404),
        Arguments.of("CUSTOMER+SUPPORT", true, 404));
  }

  static Stream<Arguments> authenticatedRetiredConfirmationMatrix() {
    return retiredConfirmationMatrix().filter(cell -> (int) cell.get()[2] == 404);
  }

  static Stream<Arguments> retiredBearerMatrix() {
    return retiredConfirmationMatrix()
        .filter(cell -> (int) cell.get()[2] == 401)
        .flatMap(
            cell ->
                Stream.of(Arguments.of("", cell.get()[2]), Arguments.of("invalid", cell.get()[2])));
  }

  @ParameterizedTest
  @MethodSource("retiredBearerMatrix")
  @DisplayName("La ruta de confirmación retirada exige bearer")
  void should_require_bearer_when_retired_confirmation_is_requested(String authorization, int code)
      throws Exception {
    assertRetiredRoute(own.toString(), authorization, code);
  }

  @ParameterizedTest
  @MethodSource("authenticatedRetiredConfirmationMatrix")
  @DisplayName("La ruta de confirmación retirada responde 404 sin efectos")
  void should_return_not_found_without_effects_when_retired_confirmation_is_authenticated(
      String role, boolean other, int code) throws Exception {
    String authorization = bearer(role.split("\\+"));
    for (String state : List.of("PENDING", "PAYING", "PAID", "REJECTED", "CANCELLED")) {
      jdbc.update("update orders set status = ? where id in (?, ?)", state, own, foreign);
      for (String id :
          List.of(
              (other ? foreign : own).toString(),
              (other ? own : foreign).toString(),
              UUID.randomUUID().toString(),
              "not-a-uuid")) {
        assertRetiredRoute(id, authorization, code);
      }
    }
  }

  private void assertRetiredRoute(String id, String authorization, int code) throws Exception {
    var before = snapshot();
    var events = jdbc.queryForList("select * from outbox_event order by id");
    clearInvocations(spiedOrders, spiedCheckoutSagas, spiedOrderEvents, spiedCheckoutCommands);
    SqlCapture.start();
    for (int attempt = 0; attempt < 2; attempt++) {
      var request = post("/api/orders/{id}/confirmation", id).secure(true);
      if (!authorization.isEmpty()) {
        request.header(
            "Authorization",
            authorization.startsWith("Bearer ") ? authorization : "Bearer " + authorization);
      }
      var result = mvc.perform(request).andExpect(status().is(code));
      if (code == 401) {
        assertProblem(result, code);
        result.andExpect(
            header().string("WWW-Authenticate", org.hamcrest.Matchers.startsWith("Bearer")));
      } else if (!result.andReturn().getResponse().getContentAsString().isBlank()) {
        result
            .andExpect(jsonPath("$.type").value("about:blank"))
            .andExpect(jsonPath("$.status").value(404));
      }
    }
    assertThat(SqlCapture.statements())
        .noneMatch(sql -> sql.contains("orders") || sql.contains("checkout_saga"));
    verifyNoInteractions(spiedOrders, spiedCheckoutSagas, spiedOrderEvents, spiedCheckoutCommands);
    before.assertSame(snapshot());
    assertThat(jdbc.queryForList("select * from outbox_event order by id"))
        .containsExactlyElementsOf(events);
    assertPaymentRequests(0);
  }

  // Tabla literal del escenario: identidad, pedido ajeno y HTTP esperado en cada estado.
  static Stream<Arguments> sagaCancellationMatrix() {
    List<Arguments> identities =
        List.of(
            Arguments.of("Anónimo", false, 401),
            Arguments.of("CUSTOMER", false, 409),
            Arguments.of("CUSTOMER", true, 404),
            Arguments.of("CUSTOMER+SUPPORT", true, 404),
            Arguments.of("CATALOG_MANAGER", false, 403),
            Arguments.of("SUPPORT", false, 403),
            Arguments.of("ADMIN", false, 403));
    return Stream.of("RESERVING_STOCK", "CAPTURING_PAYMENT", "COMPLETED", "FAILED")
        .flatMap(
            state ->
                identities.stream()
                    .map(cell -> Arguments.of(state, cell.get()[0], cell.get()[1], cell.get()[2])));
  }

  @ParameterizedTest(name = "{0} × {1} × ajeno={2}")
  @MethodSource("sagaCancellationMatrix")
  @DisplayName("Matriz de cancelación de SAGA respeta permisos y propiedad")
  void should_preserve_checkout_when_cancellation_is_rejected(
      String state, String role, boolean other, int code) throws Exception {
    UUID id = other ? foreign : own;
    seedCheckout(id, product, state);
    var request = post("/api/orders/{id}/cancellation", id).secure(true);
    if (!"Anónimo".equals(role)) {
      request.header("Authorization", bearer(role.split("\\+")));
    }
    var before = snapshot();
    var events = jdbc.queryForList("select * from outbox_event order by id");
    clearInvocations(spiedOrders, spiedCheckoutSagas);
    var result = mvc.perform(request).andExpect(status().is(code));
    assertProblem(result, code);
    if (code == 401 || code == 403) {
      verifyNoInteractions(spiedOrders, spiedCheckoutSagas);
    } else if (code == 404) {
      verifyNoInteractions(spiedCheckoutSagas);
    }
    before.assertSame(snapshot());
    assertThat(jdbc.queryForList("select * from outbox_event order by id"))
        .containsExactlyElementsOf(events);
    assertPaymentRequests(0);
  }

  void assertPaymentRequests(int count) {
    wiremock()
        .verifyThat(
            count,
            com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor(
                com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo("/authorizations")));
  }
}

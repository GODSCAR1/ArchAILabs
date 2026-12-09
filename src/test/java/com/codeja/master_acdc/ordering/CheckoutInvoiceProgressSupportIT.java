package com.codeja.master_acdc.ordering;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.codeja.master_acdc.OrderBearer;
import com.codeja.master_acdc.ordering.domain.model.Order;
import com.codeja.master_acdc.ordering.domain.model.OrderLine;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.node.ObjectNode;

class CheckoutInvoiceProgressSupportIT extends CheckoutHttpSupport {
  private static final String AT = "2026-12-08T10:02:00Z";
  private static final String ORDER_EVENTS = "ordering.order-events";

  @Test
  @DisplayName("Soporte muestra pedido pagado con factura pendiente")
  void should_show_paid_order_with_pending_invoice_when_progress_v2_is_projected()
      throws Exception {
    UUID orderId = paidOrder();
    UUID sagaId = UUID.randomUUID();
    String detailBefore = detail(orderId);
    progress(orderId, new Step(sagaId, "INVOICE_REQUESTED", "ISSUING_INVOICE", 0, 7, true));
    progress(orderId, new Step(sagaId, "INVOICE_RETRY_WARNING", "ISSUING_INVOICE", 3, 8, true));
    String support = supportToken();

    clearInvocations(spiedOrders, spiedCheckoutSagas);
    mvc.perform(
            get("/api/orders/{id}/support", orderId).header("Authorization", "Bearer " + support))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.status").value("PAID"))
        .andExpect(jsonPath("$.saga.state").value("ISSUING_INVOICE"))
        .andExpect(jsonPath("$.saga.retries").value(3))
        .andExpect(jsonPath("$.saga.deadline").exists())
        .andExpect(jsonPath("$.history[?(@.checkout.step == 'INVOICE_REQUESTED')]", hasSize(1)))
        .andExpect(
            jsonPath("$.history[?(@.checkout.step == 'INVOICE_RETRY_WARNING')]", hasSize(1)));

    String current = detail(orderId);
    assertThat(current).isEqualTo(detailBefore);
    assertThat(current).doesNotContain("sagaId");
    verifyNoInteractions(spiedOrders, spiedCheckoutSagas);
  }

  @Test
  @DisplayName("Aviso proyectado no inventa intentos ni historia")
  void should_keep_published_warning_when_later_retries_are_not_projected() throws Exception {
    UUID orderId = paidOrder();
    UUID sagaId = UUID.randomUUID();
    progress(orderId, new Step(sagaId, "INVOICE_REQUESTED", "ISSUING_INVOICE", 0, 7, true));
    progress(orderId, new Step(sagaId, "INVOICE_RETRY_WARNING", "ISSUING_INVOICE", 3, 8, true));
    String support = supportToken();

    mvc.perform(
            get("/api/orders/{id}/support", orderId).header("Authorization", "Bearer " + support))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.saga.state").value("ISSUING_INVOICE"))
        .andExpect(jsonPath("$.saga.retries").value(3))
        .andExpect(jsonPath("$.saga.deadline").value(AT))
        .andExpect(jsonPath("$.history[?(@.checkout.step == 'INVOICE_REQUESTED')]", hasSize(1)))
        .andExpect(jsonPath("$.history[?(@.checkout.step == 'INVOICE_RETRY_WARNING')]", hasSize(1)))
        .andExpect(jsonPath("$.history[?(@.checkout.step == 'COMPENSATION_RETRIED')]", hasSize(0)));
  }

  @Test
  @DisplayName("Emisión proyectada conserva contador final y tolera histórico mezclado")
  void should_keep_final_counter_and_ignore_old_progress_when_invoice_is_issued() throws Exception {
    UUID orderId = paidOrder();
    UUID sagaId = UUID.randomUUID();
    progress(orderId, new Step(sagaId, "INVOICE_REQUESTED", "ISSUING_INVOICE", 0, 7, true));
    progress(orderId, new Step(sagaId, "INVOICE_RETRY_WARNING", "ISSUING_INVOICE", 3, 8, true));
    progress(orderId, new Step(sagaId, "INVOICE_ISSUED", "COMPLETED", 5, 9, false));
    oldV1(orderId, sagaId);
    String support = supportToken();

    mvc.perform(
            get("/api/orders/{id}/support", orderId).header("Authorization", "Bearer " + support))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.status").value("PAID"))
        .andExpect(jsonPath("$.saga.state").value("COMPLETED"))
        .andExpect(jsonPath("$.saga.retries").value(5))
        .andExpect(jsonPath("$.saga.deadline").doesNotExist())
        .andExpect(jsonPath("$.history[?(@.checkout.step == 'INVOICE_ISSUED')]", hasSize(1)))
        .andExpect(jsonPath("$.history[?(@.checkout.step == 'COMPENSATION_STUCK')]", hasSize(1)));
    assertThat(jdbc.queryForObject("select count(*) from orders", Integer.class)).isEqualTo(1);
  }

  /** Pedido PAID sin pasos de checkout reales: el único progreso es el fixture v2 de cada test. */
  private UUID paidOrder() {
    Order order = pendingOrder(List.of(new OrderLine(product, 2)));
    jdbc.update(
        "insert into customers(id, name) values (?, 'Ana') on conflict (id) do nothing", customer);
    jdbc.update(
        "update orders set customer_id = ?, status = 'PAID' where id = ?", customer, order.id());
    projectFixtureOrders(Map.of(product, "Producto"));
    return order.id();
  }

  private String detail(UUID orderId) throws Exception {
    return mvc.perform(get("/api/orders/{id}", orderId).header("Authorization", "Bearer " + bearer))
        .andExpect(status().isOk())
        .andReturn()
        .getResponse()
        .getContentAsString();
  }

  private String supportToken() {
    return OrderBearer.issue(jdbc, issuer, UUID.randomUUID(), "SUPPORT");
  }

  private void oldV1(UUID orderId, UUID sagaId) throws Exception {
    var event =
        (ObjectNode)
            JSON.readTree(Path.of("api/events/order-checkout-progressed.v1.example.json").toFile());
    event.put("eventId", UUID.randomUUID().toString());
    event.put("orderId", orderId.toString());
    event.put("aggregateVersion", 2);
    var payload = (ObjectNode) event.path("payload");
    payload.put("sagaId", sagaId.toString());
    payload.put("sagaVersion", 7);
    payload.put("stepIndex", 0);
    kafkaClient().send(ORDER_EVENTS, orderId.toString(), event.toString());
    awaitProjectionConsumers();
  }

  private void progress(UUID orderId, Step step) throws Exception {
    var event =
        (ObjectNode)
            JSON.readTree(Path.of("api/events/order-checkout-progressed.v2.example.json").toFile());
    event.put("orderId", orderId.toString());
    event.put("aggregateVersion", 2);
    var payload = (ObjectNode) event.path("payload");
    payload.put("sagaId", step.sagaId().toString());
    payload.put("sagaVersion", step.sagaVersion());
    payload.put("stepIndex", 0);
    payload.put("step", step.step());
    payload.put("state", step.state());
    payload.put("retries", step.retries());
    if (step.deadline()) {
      payload.put("deadline", AT);
    } else {
      payload.remove("deadline");
    }
    payload.remove("reason");
    payload.remove("compensationStep");
    kafkaClient().send(ORDER_EVENTS, orderId.toString(), event.toString());
    awaitProjectionConsumers();
  }

  private record Step(
      UUID sagaId, String step, String state, int retries, int sagaVersion, boolean deadline) {}
}

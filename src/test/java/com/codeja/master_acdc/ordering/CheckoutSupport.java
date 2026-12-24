package com.codeja.master_acdc.ordering;

import static com.codeja.master_acdc.ordering.OrderFixtures.CREATION;

import com.codeja.master_acdc.IntegrationTest;
import com.codeja.master_acdc.billing.infrastructure.adapters.out.messaging.BillingCheckoutKafkaRelay;
import com.codeja.master_acdc.inventory.infrastructure.adapters.out.messaging.InventoryCheckoutKafkaRelay;
import com.codeja.master_acdc.ordering.application.port.CheckoutDetail;
import com.codeja.master_acdc.ordering.application.port.HandleCheckoutReplyUseCase;
import com.codeja.master_acdc.ordering.application.port.StartCheckoutCommand;
import com.codeja.master_acdc.ordering.application.port.StartCheckoutUseCase;
import com.codeja.master_acdc.ordering.domain.model.Order;
import com.codeja.master_acdc.ordering.domain.model.OrderLine;
import com.codeja.master_acdc.ordering.infrastructure.adapters.out.messaging.CheckoutCommandKafkaRelay;
import java.math.BigDecimal;
import java.time.Duration;
import java.util.Currency;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Assertions;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.kafka.KafkaContainer;

/** Base de los IT del orquestador: pedidos, SAGA, relays y respuestas contractuales. */
public abstract class CheckoutSupport extends IntegrationTest {
  static final Currency EUR = Currency.getInstance("EUR");
  private static final tools.jackson.databind.json.JsonMapper JSON =
      tools.jackson.databind.json.JsonMapper.builder().build();

  @Autowired protected KafkaContainer kafka;
  @Autowired protected JdbcTemplate jdbc;
  @Autowired protected StartCheckoutUseCase startCheckout;
  @Autowired protected HandleCheckoutReplyUseCase handleReply;
  @Autowired protected CheckoutCommandKafkaRelay checkoutRelay;
  @Autowired protected InventoryCheckoutKafkaRelay inventoryRelay;
  @Autowired protected BillingCheckoutKafkaRelay billingRelay;

  protected CheckoutKafka kafkaClient() {
    return new CheckoutKafka(kafka.getBootstrapServers());
  }

  protected Order pendingOrder(List<OrderLine> lines) {
    Order order = Order.place(UUID.randomUUID(), lines, CREATION);
    spiedOrders.save(order);
    return order;
  }

  protected void stock(UUID productId, int available) {
    jdbc.update(
        "insert into stock (product_id, available, stock_version) values (?, ?, 1)",
        productId,
        available);
  }

  protected CheckoutDetail start(UUID sagaId, Order order, String total) {
    return startCheckout.start(
        new StartCheckoutCommand(sagaId, order.id(), new BigDecimal(total), EUR));
  }

  protected void settleCheckout() {
    for (int attempt = 0; attempt < 10; attempt++) {
      checkoutRelay.publishPending();
      inventoryRelay.publishPending();
      billingRelay.publishPending();
      awaitProjectionConsumers();
      if (!outboxesEmpty()) {
        continue;
      }
      // El planificador de Facturación puede publicar una respuesta entre el lag cero y la
      // comprobación de los outboxes; se espera otra vez antes de dar el punto fijo por bueno.
      awaitProjectionConsumers();
      if (outboxesEmpty()) {
        return;
      }
    }
    Assertions.fail("checkout did not reach a fixed point");
  }

  private boolean outboxesEmpty() {
    return pendingCommands() == 0 && pendingReplies() == 0 && pendingBillingReplies() == 0;
  }

  protected void sendReply(String json, UUID sagaId) {
    kafkaClient().sendReply(json, sagaId.toString());
  }

  protected int pendingCommands() {
    return jdbc.queryForObject(
        "select count(*) from checkout_command_outbox where published_at is null", Integer.class);
  }

  protected int pendingReplies() {
    return jdbc.queryForObject(
        "select count(*) from inventory_checkout_outbox where published_at is null", Integer.class);
  }

  protected int pendingBillingReplies() {
    return jdbc.queryForObject(
        "select count(*) from billing_checkout_outbox where published_at is null", Integer.class);
  }

  protected List<Map<String, Object>> invoiceRows(UUID sagaId) {
    return jdbc.queryForList(
        "select * from billing_invoice where saga_id = ? order by invoice_id", sagaId);
  }

  protected int commands(String topic, UUID sagaId) {
    return jdbc.queryForObject(
        """
        select count(*) from checkout_command_outbox where topic = ? and saga_id = ?
        """,
        Integer.class,
        topic,
        sagaId);
  }

  protected String sagaState(UUID sagaId) {
    List<String> states =
        jdbc.queryForList("select state from checkout_saga where id = ?", String.class, sagaId);
    return states.isEmpty() ? null : states.getFirst();
  }

  protected String sagaReason(UUID sagaId) {
    return jdbc.queryForObject(
        "select reason from checkout_saga where id = ?", String.class, sagaId);
  }

  protected int sagaVersion(UUID sagaId) {
    return jdbc.queryForObject(
        "select version from checkout_saga where id = ?", Integer.class, sagaId);
  }

  protected String orderStatus(UUID orderId) {
    return jdbc.queryForObject("select status from orders where id = ?", String.class, orderId);
  }

  protected int available(UUID productId) {
    return jdbc.queryForObject(
        "select available from stock where product_id = ?", Integer.class, productId);
  }

  protected List<String> events(UUID orderId) {
    return jdbc.queryForList(
        """
        select event_type from outbox_event
        where aggregate_id = ? and event_type not like 'order.checkout-progressed.%'
        order by aggregate_version, id
        """,
        String.class, orderId);
  }

  /** Historia durable completa: ciclo de vida y pasos del coordinador en orden observado. */
  protected List<String> durableHistory(UUID orderId) {
    return jdbc.queryForList(
        """
        select event_type from outbox_event
        where aggregate_id = ?
        order by aggregate_version, id
        """,
        String.class,
        orderId);
  }

  protected List<ProgressRow> progressRows(UUID orderId) {
    return jdbc.query(
        """
        select message::text as message from outbox_event
        where aggregate_id = ? and event_type = 'order.checkout-progressed.v2'
        order by aggregate_version, id
        """,
        (row, index) -> new ProgressRow(JSON.readTree(row.getString("message"))),
        orderId);
  }

  protected record ProgressRow(tools.jackson.databind.JsonNode message) {
    protected String step() {
      return message.path("payload").path("step").asText();
    }

    protected int sagaVersion() {
      return message.path("payload").path("sagaVersion").asInt();
    }
  }

  protected Duration checkoutTimeout() {
    return Duration.ofSeconds(30);
  }

  protected void awaitSagaState(UUID sagaId, String expected) {
    Awaitility.await()
        .atMost(checkoutTimeout())
        .untilAsserted(() -> Assertions.assertEquals(expected, sagaState(sagaId)));
  }

  protected PurchaseSnapshot purchaseSnapshot() {
    return new PurchaseSnapshot(
        jdbc.queryForList("select * from orders order by id"),
        jdbc.queryForList("select * from order_lines order by order_id, product_id"),
        jdbc.queryForList("select * from outbox_event order by id"),
        new CheckoutRows(
            jdbc.queryForList("select * from checkout_saga order by id"),
            jdbc.queryForList("select * from checkout_command_outbox order by id")),
        jdbc.queryForList("select * from stock order by product_id"));
  }

  protected record CheckoutRows(
      List<Map<String, Object>> sagas, List<Map<String, Object>> commands) {}

  protected record PurchaseSnapshot(
      List<Map<String, Object>> orders,
      List<Map<String, Object>> lines,
      List<Map<String, Object>> events,
      CheckoutRows checkout,
      List<Map<String, Object>> stock) {
    protected void assertSame(PurchaseSnapshot actual) {
      Assertions.assertEquals(this, actual);
    }
  }
}

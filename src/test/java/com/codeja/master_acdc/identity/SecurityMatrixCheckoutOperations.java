package com.codeja.master_acdc.identity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;
import org.bson.Document;
import org.junit.jupiter.params.provider.Arguments;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.test.json.JsonContent;
import org.springframework.test.web.servlet.ResultActions;
import tools.jackson.databind.JsonNode;

/** Celdas y aserciones del paso 8; no configura otro contexto de integración. */
final class SecurityMatrixCheckoutOperations {
  private static final String PROBLEMS = "https://api.master-acdc.dev/problems/";
  private final SecurityMatrixSupport support;
  private final Clock clock;

  SecurityMatrixCheckoutOperations(SecurityMatrixSupport support, Clock clock) {
    this.support = support;
    this.clock = clock;
  }

  static Stream<Arguments> matrix() {
    return Stream.of("READ", "RETRY_REFUND", "RETRY_RELEASE")
        .flatMap(
            operation -> Stream.of("own", "foreign").flatMap(target -> cells(operation, target)));
  }

  private static Stream<Arguments> cells(String operation, String target) {
    var roles = List.of("Anónimo", "CUSTOMER", "CATALOG_MANAGER", "SUPPORT", "ADMIN");
    var codes =
        "READ".equals(operation)
            ? List.of(401, 403, 403, 200, 200)
            : List.of(401, 403, 403, 403, 202);
    return java.util.stream.IntStream.range(0, roles.size())
        .mapToObj(index -> Arguments.of(operation, target, roles.get(index), codes.get(index)));
  }

  static Stream<Arguments> deniedMatrix() {
    return Stream.of("READ", "RETRY_REFUND", "RETRY_RELEASE")
        .flatMap(
            operation ->
                Stream.of("own", "foreign", "missing")
                    .flatMap(target -> deniedCells(operation, target)));
  }

  private static Stream<Arguments> deniedCells(String operation, String target) {
    var roles =
        "READ".equals(operation)
            ? List.of("CUSTOMER", "CATALOG_MANAGER", "UNKNOWN")
            : List.of("CUSTOMER", "CATALOG_MANAGER", "SUPPORT", "CUSTOMER+SUPPORT", "UNKNOWN");
    return roles.stream().map(role -> Arguments.of(operation, target, role, 403));
  }

  void exercise(String operation, String target, String role, int code) throws Exception {
    UUID orderId = targetId(target);
    UUID sagaId = UUID.randomUUID();
    String step = "RETRY_RELEASE".equals(operation) ? "RELEASE_STOCK" : "REFUND_PAYMENT";
    if (!"missing".equals(target)) {
      seed(orderId, sagaId, step);
    }
    var request =
        "READ".equals(operation)
            ? get("/api/orders/{id}/support", orderId)
            : post("/api/orders/{id}/checkout/compensation-retry", orderId);
    request.secure(true);
    if (!"Anónimo".equals(role)) {
      request.header("Authorization", support.bearer(role.split("\\+")));
    }
    var before = support.snapshot();
    var events = events();
    var result = support.mvc.perform(request).andExpect(status().is(code));
    if (code == 401 || code == 403) {
      assertDenied(result, code);
      before.assertSame(support.snapshot());
      assertThat(events()).containsExactlyElementsOf(events);
    } else if ("READ".equals(operation)) {
      assertRead(result, orderId, sagaId);
      before.assertSame(support.snapshot());
      assertThat(events()).containsExactlyElementsOf(events);
    } else {
      assertRetried(result, new Retry(orderId, sagaId, step), before, events);
    }
  }

  private UUID targetId(String target) {
    return switch (target) {
      case "own" -> support.own;
      case "foreign" -> support.foreign;
      case "missing" -> UUID.randomUUID();
      default -> throw new IllegalArgumentException("Unknown target: " + target);
    };
  }

  private void seed(UUID orderId, UUID sagaId, String step) {
    String reason = "REFUND_PAYMENT".equals(step) ? "PAYMENT_TIMEOUT" : "INVENTORY_TIMEOUT";
    String lines =
        support.json.writeValueAsString(
            List.of(Map.of("productId", support.product.toString(), "quantity", 2)));
    support.jdbc.update(
        """
        insert into checkout_saga
        (id, order_id, lines, total, currency, policy, state, deadline, retries, reason,
         compensation_step, payment_requested, version)
        values (?, ?, cast(? as jsonb), 200.00, 'COP',
          '{"reservationTimeout":"PT10S","paymentTimeout":"PT30S",
            "refundTimeout":"PT30S","releaseTimeout":"PT10S",
            "invoiceTimeout":"PT30S"}'::jsonb,
          'COMPENSATION_STUCK', null, 3, ?, ?, ?, 7)
        """,
        sagaId,
        orderId,
        lines,
        reason,
        step,
        "REFUND_PAYMENT".equals(step));
    seedView(orderId, sagaId, reason, step);
  }

  private void seedView(UUID orderId, UUID sagaId, String reason, String step) {
    Instant at = clock.instant();
    Document progress =
        new Document("sagaId", sagaId)
            .append("sagaVersion", 7)
            .append("stepIndex", 0)
            .append("step", "COMPENSATION_STUCK")
            .append("state", "COMPENSATION_STUCK")
            .append("retries", 3)
            .append("reason", reason)
            .append("compensationStep", step);
    Document event =
        new Document("eventId", UUID.randomUUID())
            .append("type", "OrderCheckoutProgressed")
            .append("occurredAt", java.util.Date.from(at))
            .append("aggregateVersion", 1)
            .append("checkout", progress);
    var updated =
        support.projectionMongo.updateFirst(
            Query.query(Criteria.where("_id").is(orderId).and("snapshotComplete").is(true)),
            new Update().set("checkout", progress).set("eventHistory", List.of(event)),
            "order_details");
    assertThat(updated.getMatchedCount()).isOne();
  }

  private static void assertDenied(ResultActions result, int code) throws Exception {
    String type = code == 401 ? "unauthorized" : "forbidden";
    result
        .andExpect(content().contentTypeCompatibleWith("application/problem+json"))
        .andExpect(jsonPath("$.status").value(code))
        .andExpect(jsonPath("$.type").value(PROBLEMS + type));
    if (code == 401) {
      result.andExpect(
          header().string("WWW-Authenticate", org.hamcrest.Matchers.startsWith("Bearer")));
    }
  }

  private static void assertRead(ResultActions result, UUID orderId, UUID sagaId) throws Exception {
    result
        .andExpect(jsonPath("$.id").value(orderId.toString()))
        .andExpect(jsonPath("$.status").value("PENDING"))
        .andExpect(jsonPath("$.saga.sagaId").value(sagaId.toString()))
        .andExpect(jsonPath("$.saga.state").value("COMPENSATION_STUCK"))
        .andExpect(jsonPath("$.saga.sagaVersion").value(7))
        .andExpect(jsonPath("$.saga.retries").value(3))
        .andExpect(
            jsonPath("$.history[?(@.type == 'OrderCheckoutProgressed')].checkout.step")
                .value(org.hamcrest.Matchers.contains("COMPENSATION_STUCK")));
  }

  private void assertRetried(
      ResultActions result,
      Retry retry,
      SecurityMatrixSupport.Snapshot before,
      List<Map<String, Object>> oldEvents)
      throws Exception {
    result
        .andExpect(content().string(""))
        .andExpect(header().string("Location", "/api/orders/" + retry.orderId() + "/support"));
    var published = progressRows(retry.orderId());
    assertThat(published).hasSize(2);
    assertThat(published).extracting(row -> row.get("event_id")).doesNotHaveDuplicates();
    Instant occurredAt = assertProgress(published.getFirst(), retry, 0, "COMPENSATION_RELAUNCHED");
    assertThat(assertProgress(published.getLast(), retry, 1, retry.started()))
        .isEqualTo(occurredAt);
    var after = support.snapshot();
    var expected = before.copy();
    updateExpectedSaga(expected, after, retry, occurredAt);
    assertCommand(expected, after, retry);
    expected.assertSame(after);
    var expectedEvents = new ArrayList<>(oldEvents);
    expectedEvents.addAll(published);
    assertThat(events()).containsExactlyElementsOf(expectedEvents);
  }

  private Instant assertProgress(Map<String, Object> row, Retry retry, int index, String step) {
    assertThat(row).containsEntry("aggregate_id", retry.orderId());
    assertThat(row).containsEntry("aggregate_version", 1);
    assertThat(row).containsEntry("event_type", "order.checkout-progressed.v2");
    assertThat(row).containsEntry("published_at", null);
    JsonNode message = support.json.readTree(row.get("message").toString());
    assertThat(message.get("eventId").asString()).isEqualTo(row.get("event_id").toString());
    assertThat(message.get("type").asString()).isEqualTo("OrderCheckoutProgressed");
    assertThat(message.get("version").asInt()).isEqualTo(2);
    assertThat(message.get("orderId").asString()).isEqualTo(retry.orderId().toString());
    assertThat(message.get("aggregateVersion").asInt()).isOne();
    JsonNode payload = message.get("payload");
    assertThat(payload.get("sagaId").asString()).isEqualTo(retry.sagaId().toString());
    assertThat(payload.get("sagaVersion").asInt()).isEqualTo(8);
    assertThat(payload.get("stepIndex").asInt()).isEqualTo(index);
    assertThat(payload.get("step").asString()).isEqualTo(step);
    assertThat(payload.get("state").asString()).isEqualTo(retry.state());
    assertThat(payload.get("retries").asInt()).isZero();
    assertThat(payload.get("reason").asString()).isEqualTo(retry.reason());
    assertThat(payload.get("compensationStep").asString()).isEqualTo(retry.step());
    Instant at = Instant.parse(message.get("occurredAt").asString());
    assertThat(Instant.parse(payload.get("deadline").asString()))
        .isEqualTo(at.plusSeconds(retry.seconds()));
    assertThat(((Timestamp) row.get("occurred_at")).toInstant()).isEqualTo(at);
    return at;
  }

  private static void updateExpectedSaga(
      SecurityMatrixSupport.Snapshot expected,
      SecurityMatrixSupport.Snapshot after,
      Retry retry,
      Instant occurredAt) {
    var old =
        expected.checkout().sagas().stream()
            .filter(row -> retry.sagaId().equals(row.get("id")))
            .findFirst()
            .orElseThrow();
    var actual =
        after.checkout().sagas().stream()
            .filter(row -> retry.sagaId().equals(row.get("id")))
            .findFirst()
            .orElseThrow();
    assertThat(((Timestamp) actual.get("updated_at")).toInstant())
        .isAfterOrEqualTo(((Timestamp) old.get("updated_at")).toInstant());
    var changed = new HashMap<>(old);
    changed.put("state", retry.state());
    changed.put("version", 8);
    changed.put("retries", 0);
    changed.put("deadline", Timestamp.from(occurredAt.plusSeconds(retry.seconds())));
    changed.put("updated_at", actual.get("updated_at"));
    expected.checkout().sagas().set(expected.checkout().sagas().indexOf(old), changed);
  }

  private void assertCommand(
      SecurityMatrixSupport.Snapshot expected, SecurityMatrixSupport.Snapshot after, Retry retry) {
    var added =
        after.checkout().commands().stream()
            .filter(row -> retry.sagaId().equals(row.get("saga_id")))
            .toList();
    assertThat(added).hasSize(1);
    var row = added.getFirst();
    assertThat(row).containsEntry("topic", retry.topic()).containsEntry("published_at", null);
    assertThat(row.get("event_id")).isInstanceOf(UUID.class);
    assertThat(row.get("occurred_at")).isInstanceOf(Timestamp.class);
    assertThat(new JsonContent(row.get("message").toString()))
        .isStrictlyEqualTo(
            """
            {"eventId":"%s","type":"%s","version":1,"occurredAt":"%s",
             "sagaId":"%s","orderId":"%s","payload":{}}
            """
                .formatted(
                    row.get("event_id"),
                    retry.command(),
                    ((Timestamp) row.get("occurred_at")).toInstant(),
                    retry.sagaId(),
                    retry.orderId()));
    expected.checkout().commands().add(row);
  }

  private List<Map<String, Object>> events() {
    return support.jdbc.queryForList(
        """
        select * from outbox_event order by id
        """);
  }

  private List<Map<String, Object>> progressRows(UUID orderId) {
    return support.jdbc.queryForList(
        """
        select * from outbox_event
        where aggregate_id = ? and event_type = 'order.checkout-progressed.v2'
        order by id
        """,
        orderId);
  }

  private record Retry(UUID orderId, UUID sagaId, String step) {
    String state() {
      return "REFUND_PAYMENT".equals(step) ? "REFUNDING_PAYMENT" : "RELEASING_STOCK";
    }

    String reason() {
      return "REFUND_PAYMENT".equals(step) ? "PAYMENT_TIMEOUT" : "INVENTORY_TIMEOUT";
    }

    String started() {
      return "REFUND_PAYMENT".equals(step) ? "REFUND_STARTED" : "RELEASE_STARTED";
    }

    long seconds() {
      return "REFUND_PAYMENT".equals(step) ? 30 : 10;
    }

    String command() {
      return "REFUND_PAYMENT".equals(step) ? "RefundPayment" : "ReleaseStock";
    }

    String topic() {
      return "REFUND_PAYMENT".equals(step)
          ? "payments.checkout-commands"
          : "inventory.checkout-commands";
    }
  }
}

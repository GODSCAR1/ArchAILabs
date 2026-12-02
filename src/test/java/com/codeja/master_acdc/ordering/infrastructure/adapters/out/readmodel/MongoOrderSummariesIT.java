package com.codeja.master_acdc.ordering.infrastructure.adapters.out.readmodel;

import static org.assertj.core.api.Assertions.assertThat;

import com.codeja.master_acdc.IntegrationTest;
import com.codeja.master_acdc.ordering.application.port.OrderSummaryQuery;
import com.codeja.master_acdc.ordering.domain.model.OrderListingCriteria;
import com.codeja.master_acdc.ordering.domain.model.OrderReadScope;
import com.codeja.master_acdc.ordering.domain.model.OrderStatus;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

class MongoOrderSummariesIT extends IntegrationTest {
  @Autowired org.springframework.data.mongodb.core.MongoTemplate mongo;

  @Test
  void should_hide_incomplete_snapshot_when_status_already_matches() {
    mongo.insert(
        new OrderSummaryDocument(PAID, CUSTOMER, "Ana", 1, 3, null, OrderStatus.PAID, 3, false),
        "order_summaries");
    assertThat(adapter.findByStatus(globalPaid())).isEmpty();
    assertThat(
            adapter.findByStatus(
                new OrderListingCriteria(
                    OrderStatus.PAID, new OrderReadScope.Own(CUSTOMER), "id ASC")))
        .isEmpty();
  }

  @Test
  void should_sort_entire_filtered_list_when_all_fields_directions_and_null_names_are_used() {
    var expected = seedSortableSummaries();
    for (String field : List.of("id", "customerName", "lineCount", "totalUnits")) {
      for (String direction : List.of("ASC", "DESC")) {
        var comparator = referenceComparator(field);
        if ("DESC".equals(direction)) {
          comparator = comparator.reversed();
        }
        var sorted =
            expected.stream().sorted(comparator.thenComparing(s -> s.id().toString())).toList();
        assertThat(
                adapter.findByStatus(
                    new OrderListingCriteria(
                        OrderStatus.PAID,
                        new OrderReadScope.Own(CUSTOMER),
                        field + " " + direction)))
            .containsExactlyElementsOf(sorted);
      }
    }
  }

  private List<com.codeja.master_acdc.ordering.domain.model.OrderSummary> seedSortableSummaries() {
    var expected =
        new java.util.ArrayList<com.codeja.master_acdc.ordering.domain.model.OrderSummary>();
    for (int i = 0; i < 121; i++) {
      UUID id = new UUID(0, i + 1);
      String name = i == 120 ? null : i < 60 ? "Ana" : "Bob";
      mongo.insert(
          new OrderSummaryDocument(
              id, CUSTOMER, name, i % 3, i % 5, null, OrderStatus.PAID, 1, true),
          "order_summaries");
      expected.add(
          new com.codeja.master_acdc.ordering.domain.model.OrderSummary(id, name, i % 3, i % 5));
    }
    return expected;
  }

  private java.util.Comparator<com.codeja.master_acdc.ordering.domain.model.OrderSummary>
      referenceComparator(String field) {
    return switch (field) {
      case "id" -> java.util.Comparator.comparing(s -> s.id().toString());
      case "customerName" ->
          java.util.Comparator.comparing(
              com.codeja.master_acdc.ordering.domain.model.OrderSummary::customerName,
              java.util.Comparator.nullsLast(java.util.Comparator.naturalOrder()));
      case "lineCount" ->
          java.util.Comparator.comparingInt(
              com.codeja.master_acdc.ordering.domain.model.OrderSummary::lineCount);
      case "totalUnits" ->
          java.util.Comparator.comparingInt(
              com.codeja.master_acdc.ordering.domain.model.OrderSummary::totalUnits);
      default -> throw new IllegalArgumentException(field);
    };
  }

  private static final UUID CUSTOMER = UUID.fromString("550e8400-e29b-41d4-a716-446655440000");
  private static final UUID PAID = UUID.fromString("550e8400-e29b-41d4-a716-446655440001");
  private static final UUID PENDING = UUID.fromString("550e8400-e29b-41d4-a716-446655440002");
  private static final UUID PRODUCT_A = UUID.fromString("11111111-1111-1111-1111-111111111111");
  private static final UUID PRODUCT_B = UUID.fromString("22222222-2222-2222-2222-222222222222");

  @Autowired OrderSummaryQuery adapter;
  @Autowired JdbcTemplate jdbcTemplate;

  @BeforeEach
  void cleanDatabase() {
    jdbcTemplate.update("delete from order_lines");
    jdbcTemplate.update("delete from orders");
    jdbcTemplate.update("delete from customers");
  }

  @Test
  @DisplayName("Listado ordenado por unidades descendentes")
  void should_order_summaries_when_sort_requests_descending_units() {
    insertOrder(PAID, "PAID", 2);
    insertOrder(PENDING, "PAID", 3);
    projectFixtureOrders(java.util.Map.of());
    assertThat(
            adapter.findByStatus(
                new OrderListingCriteria(
                    OrderStatus.PAID, OrderReadScope.Global.INSTANCE, "totalUnits DESC")))
        .extracting(summary -> summary.id())
        .containsExactly(PENDING, PAID);
  }

  @Test
  @DisplayName("Pedidos PAID listados con nombre y métricas")
  void should_map_customer_name_and_line_metrics_when_paid_orders_exist() {
    insertCustomer();
    insertOrder(PAID, "PAID", 3, 2);
    projectFixtureOrders(java.util.Map.of());

    var summaries = adapter.findByStatus(globalPaid());

    assertThat(summaries)
        .singleElement()
        .satisfies(
            summary -> {
              assertThat(summary.id()).isEqualTo(PAID);
              assertThat(summary.customerName()).isEqualTo("Ada Lovelace");
              assertThat(summary.lineCount()).isEqualTo(2);
              assertThat(summary.totalUnits()).isEqualTo(5);
            });
  }

  @Test
  @DisplayName("Un pedido PENDING no aparece al solicitar PAID")
  void should_filter_orders_by_exact_status_when_pending_and_paid_exist() {
    insertOrder(PAID, "PAID", 3);
    insertOrder(PENDING, "PENDING", 2);
    projectFixtureOrders(java.util.Map.of());

    assertThat(adapter.findByStatus(globalPaid()))
        .extracting(summary -> summary.id())
        .containsExactly(PAID);
  }

  @Test
  @DisplayName("Sin pedidos PAID")
  void should_return_empty_list_when_no_order_has_requested_status() {
    assertThat(adapter.findByStatus(globalPaid())).isEmpty();
  }

  @Test
  @DisplayName("Pedido cuyo cliente no existe")
  void should_return_null_customer_name_when_customer_does_not_exist() {
    insertOrder(PAID, "PAID", 3);
    projectFixtureOrders(java.util.Map.of());

    assertThat(adapter.findByStatus(globalPaid()))
        .singleElement()
        .satisfies(
            summary -> {
              assertThat(summary.customerName()).isNull();
            });
  }

  @Test
  void should_count_zero_lines_when_order_has_no_lines() {
    insertCustomer();
    insertOrder(PAID, "PAID");
    projectFixtureOrders(java.util.Map.of());

    assertThat(adapter.findByStatus(globalPaid()))
        .singleElement()
        .satisfies(
            summary -> {
              assertThat(summary.lineCount()).isZero();
              assertThat(summary.totalUnits()).isZero();
            });
  }

  private void insertCustomer() {
    jdbcTemplate.update("insert into customers (id, name) values (?, ?)", CUSTOMER, "Ada Lovelace");
  }

  @Test
  void should_filter_in_database_when_own_or_empty_scope_is_requested() {
    insertOrder(PAID, "PAID", 3);
    insertOrder(PENDING, "PAID", 2);
    UUID other = UUID.randomUUID();
    jdbcTemplate.update("update orders set customer_id=? where id=?", other, PENDING);
    projectFixtureOrders(java.util.Map.of());
    assertThat(
            adapter.findByStatus(
                new OrderListingCriteria(
                    OrderStatus.PAID, new OrderReadScope.Own(CUSTOMER), "id ASC")))
        .extracting(summary -> summary.id())
        .containsExactly(PAID);
    assertThat(
            adapter.findByStatus(
                new OrderListingCriteria(
                    OrderStatus.PAID, new OrderReadScope.Own(UUID.randomUUID()), "id ASC")))
        .isEmpty();
    assertThat(
            adapter.findByStatus(
                new OrderListingCriteria(OrderStatus.PAID, OrderReadScope.None.INSTANCE, "id ASC")))
        .isEmpty();
    assertThat(adapter.findByStatus(globalPaid())).hasSize(2);
  }

  private OrderListingCriteria globalPaid() {
    return new OrderListingCriteria(OrderStatus.PAID, OrderReadScope.Global.INSTANCE, "id ASC");
  }

  private void insertOrder(UUID orderId, String status, int... quantities) {
    jdbcTemplate.update(
        "insert into orders (id, customer_id, status) values (?, ?, ?)", orderId, CUSTOMER, status);
    List<UUID> products = List.of(PRODUCT_A, PRODUCT_B);
    for (int index = 0; index < quantities.length; index++) {
      jdbcTemplate.update(
          "insert into order_lines (order_id, product_id, quantity) values (?, ?, ?)",
          orderId,
          products.get(index),
          quantities[index]);
    }
  }
}

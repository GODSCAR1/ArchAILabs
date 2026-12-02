package com.codeja.master_acdc.ordering.infrastructure.adapters.out.persistence;

import static org.assertj.core.api.Assertions.assertThat;

import com.codeja.master_acdc.IntegrationTest;
import com.codeja.master_acdc.ordering.application.port.OrderSummaryQuery;
import com.codeja.master_acdc.ordering.domain.model.OrderListingCriteria;
import com.codeja.master_acdc.ordering.domain.model.OrderReadScope;
import com.codeja.master_acdc.ordering.domain.model.OrderStatus;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

class OrderSummaryQueryAdapterQueryCountIT extends IntegrationTest {

  private static final UUID PRODUCT_A = UUID.fromString("11111111-1111-1111-1111-111111111111");
  private static final UUID PRODUCT_B = UUID.fromString("22222222-2222-2222-2222-222222222222");
  private static final int ORDER_COUNT = 120;

  @Autowired JdbcTemplate jdbcTemplate;
  @Autowired EntityManager entityManager;
  @Autowired EntityManagerFactory entityManagerFactory;
  @Autowired OrderSummaryQuery adapter;
  @Autowired PlatformTransactionManager manager;

  @BeforeEach
  void cleanDatabase() {
    jdbcTemplate.update("delete from order_lines");
    jdbcTemplate.update("delete from orders");
    jdbcTemplate.update("delete from customers");
  }

  @Test
  void should_use_zero_order_queries_when_listing_one_hundred_twenty_paid_orders() {
    insertData();
    projectFixtureOrders(java.util.Map.of());
    new TransactionTemplate(manager)
        .executeWithoutResult(
            status -> {
              entityManager.flush();
              entityManager.clear();
            });
    Statistics statistics = statistics();
    statistics.clear();

    // Lab S12 (RBAC): el listado exige alcance explícito; global = lectura con order:read-any.
    var summaries =
        adapter.findByStatus(
            new OrderListingCriteria(OrderStatus.PAID, OrderReadScope.Global.INSTANCE, "id ASC"));

    assertThat(summaries).hasSize(ORDER_COUNT);
    assertThat(statistics.getPrepareStatementCount())
        .as("findByStatus() no debe depender del número de pedidos; ¿hay un N+1?")
        .isZero();
    assertThat(summaries)
        .allSatisfy(
            summary -> {
              assertThat(summary.lineCount()).isEqualTo(2);
              assertThat(summary.totalUnits()).isEqualTo(3);
            });
  }

  private void insertData() {
    List<Object[]> customers =
        java.util.stream.IntStream.range(0, ORDER_COUNT)
            .mapToObj(index -> new Object[] {idFor(index), "Customer " + index})
            .toList();
    jdbcTemplate.batchUpdate("insert into customers (id, name) values (?, ?)", customers);

    List<Object[]> orders =
        java.util.stream.IntStream.range(0, ORDER_COUNT)
            .mapToObj(index -> new Object[] {idFor(index + ORDER_COUNT), idFor(index), "PAID"})
            .toList();
    jdbcTemplate.batchUpdate(
        "insert into orders (id, customer_id, status) values (?, ?, ?)", orders);

    List<Object[]> lines =
        java.util.stream.IntStream.range(0, ORDER_COUNT)
            .boxed()
            .flatMap(
                index ->
                    java.util.stream.Stream.of(
                        new Object[] {idFor(index + ORDER_COUNT), PRODUCT_A, 1},
                        new Object[] {idFor(index + ORDER_COUNT), PRODUCT_B, 2}))
            .toList();
    jdbcTemplate.batchUpdate(
        "insert into order_lines (order_id, product_id, quantity) values (?, ?, ?)", lines);
  }

  private Statistics statistics() {
    return entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
  }

  private static UUID idFor(int index) {
    return UUID.nameUUIDFromBytes(("query-count-" + index).getBytes(StandardCharsets.UTF_8));
  }
}

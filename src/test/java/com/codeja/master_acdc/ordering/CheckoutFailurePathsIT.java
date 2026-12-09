package com.codeja.master_acdc.ordering;

import static org.assertj.core.api.Assertions.assertThat;

import com.codeja.master_acdc.ordering.CheckoutPaymentsLedger.Ledger;
import com.codeja.master_acdc.ordering.CheckoutWorkload.Scenario;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

class CheckoutFailurePathsIT extends CheckoutFailurePathsSupport {
  private static final Logger LOG = LoggerFactory.getLogger(CheckoutFailurePathsIT.class);

  @Test
  @DisplayName("Cinco caminos de checkout conservan los saldos medidos")
  void should_keep_stock_and_money_when_the_five_paths_end() throws Exception {
    long started = System.nanoTime();
    openParticipant();
    LOG.info("participant_startup_ms={} origen=proceso_hijo", millis(started));
    for (Fixture fixture : tableFixtures().values()) {
      Purchase purchase = execute(fixture);
      Ledger ledger = participant.movements(List.of(purchase.sagaId()));
      assertRow(purchase, fixture, ledger);
      LOG.info(
          "path={} saga={} captured={} refunded={} net={} stock={}",
          purchase.scenario(),
          purchase.sagaId(),
          ledger.captured(purchase.sagaId()).amount(),
          ledger.refunded(purchase.sagaId()).amount(),
          ledger.net(purchase.sagaId()),
          available(fixture.product()));
    }
  }

  @Test
  @DisplayName("Fallos compensados restituyen stock y dinero")
  void should_restore_stock_and_money_when_failures_are_compensated() throws Exception {
    CheckoutWorkload workload =
        CheckoutWorkload.fromProperty(System.getProperty(CheckoutWorkload.SEED_PROPERTY));
    LOG.info("checkout.failure.seed={}", workload.seed());
    long started = System.nanoTime();
    openParticipant();
    long startupMillis = millis(started);
    Map<Scenario, Fixture> fixtures = batchFixtures();
    Map<UUID, Integer> initial = initialStocks(fixtures);
    long batchStarted = System.nanoTime();
    List<Purchase> purchases = new ArrayList<>();
    for (Scenario scenario : workload.plan()) {
      purchases.add(execute(fixtures.get(scenario)));
    }
    LOG.info(
        "participant_startup_ms={} hundred_purchases_ms={} startup_plus_hundred_ms={} seed={}",
        startupMillis,
        millis(batchStarted),
        millis(started),
        workload.seed());
    assertBatch(purchases, initial);
  }

  private void assertRow(Purchase purchase, Fixture fixture, Ledger ledger) {
    boolean completed = purchase.scenario() == Scenario.COMPLETED;
    assertThat(sagaState(purchase.sagaId())).isEqualTo(completed ? "COMPLETED" : "FAILED");
    assertThat(sagaState(purchase.sagaId())).isNotEqualTo("COMPENSATION_STUCK");
    assertThat(orderStatus(purchase.sagaId())).isEqualTo(completed ? "PAID" : "REJECTED");
    if (!completed) {
      assertThat(sagaReason(purchase.sagaId())).isEqualTo(reason(purchase.scenario()));
    }
    assertThat(available(fixture.product()))
        .isEqualTo(completed ? fixture.initialStock() - 1 : fixture.initialStock());
    assertMoney(purchase, ledger);
    assertIdentity(purchase);
    assertInvoices(purchase);
  }

  private void assertBatch(List<Purchase> purchases, Map<UUID, Integer> initial) {
    List<UUID> sagas = purchases.stream().map(Purchase::sagaId).toList();
    assertThat(sagas).hasSize(100).doesNotHaveDuplicates();
    Ledger ledger = participant.movements(sagas);
    purchases.forEach(this::assertTerminal);
    purchases.forEach(this::assertInvoices);
    purchases.forEach(purchase -> assertMoney(purchase, ledger));
    assertStocks(purchases, initial);
    assertInvoiceTotals(purchases);
    BigDecimal completed =
        purchases.stream()
            .filter(purchase -> purchase.scenario() == Scenario.COMPLETED)
            .map(Purchase::total)
            .reduce(BigDecimal.ZERO, BigDecimal::add);
    assertThat(ledger.capturedTotal(sagas).subtract(ledger.refundedTotal(sagas)))
        .as("cobrado menos devuelto = importes de las COMPLETED")
        .isEqualByComparingTo(completed);
    assertClosedValues(ledger, sagas, initial);
    LOG.info(
        "distribution={}",
        purchases.stream()
            .collect(Collectors.groupingBy(Purchase::scenario, Collectors.counting())));
  }

  private void assertTerminal(Purchase purchase) {
    boolean completed = purchase.scenario() == Scenario.COMPLETED;
    assertThat(sagaState(purchase.sagaId())).isIn("COMPLETED", "FAILED");
    assertThat(sagaState(purchase.sagaId())).isNotEqualTo("COMPENSATION_STUCK");
    assertThat(orderStatus(purchase.sagaId())).isEqualTo(completed ? "PAID" : "REJECTED");
    if (!completed) {
      assertThat(sagaReason(purchase.sagaId())).isEqualTo(reason(purchase.scenario()));
    }
    assertIdentity(purchase);
  }

  private static void assertMoney(Purchase purchase, Ledger ledger) {
    BigDecimal captured = expectedCaptured(purchase.scenario(), purchase.total());
    BigDecimal refunded = expectedRefunded(purchase.scenario(), purchase.total());
    assertThat(ledger.captured(purchase.sagaId()).amount()).isEqualByComparingTo(captured);
    assertThat(ledger.refunded(purchase.sagaId()).amount()).isEqualByComparingTo(refunded);
    assertThat(ledger.net(purchase.sagaId())).isEqualByComparingTo(captured.subtract(refunded));
    assertThat(ledger.captured(purchase.sagaId()).count())
        .isEqualTo(captured.signum() == 0 ? 0 : 1);
    assertThat(ledger.refunded(purchase.sagaId()).count())
        .isEqualTo(refunded.signum() == 0 ? 0 : 1);
  }

  private void assertInvoices(Purchase purchase) {
    List<Map<String, Object>> invoices = invoiceRows(purchase.sagaId());
    if (purchase.scenario() != Scenario.COMPLETED) {
      assertThat(invoices).as("una compra fallida no emite factura").isEmpty();
      return;
    }
    assertThat(invoices)
        .as("una compra completada emite exactamente una factura")
        .singleElement()
        .satisfies(
            invoice -> {
              assertThat(invoice.get("order_id")).isEqualTo(purchase.sagaId());
              assertThat((BigDecimal) invoice.get("total")).isEqualByComparingTo(purchase.total());
              assertThat(invoice.get("currency")).isEqualTo("COP");
            });
  }

  private void assertInvoiceTotals(List<Purchase> purchases) {
    BigDecimal invoiced =
        purchases.stream()
            .filter(purchase -> purchase.scenario() == Scenario.COMPLETED)
            .map(purchase -> (BigDecimal) invoiceRows(purchase.sagaId()).getFirst().get("total"))
            .reduce(BigDecimal.ZERO, BigDecimal::add);
    assertThat(invoiced).as("veinte facturas de 100.00").isEqualByComparingTo("2000.00");
  }

  private void assertIdentity(Purchase purchase) {
    List<Map<String, Object>> lines =
        jdbc.queryForList(
            "select product_id, quantity from order_lines where order_id = ?", purchase.sagaId());
    assertThat(lines).hasSize(1);
    assertThat(lines.getFirst().get("product_id")).isEqualTo(purchase.product());
    assertThat(lines.getFirst().get("quantity")).isEqualTo(1);
    assertThat(fixedTotal(purchase.sagaId())).isEqualByComparingTo(purchase.total());
    assertThat(currency(purchase.sagaId())).isEqualTo("COP");
  }

  private void assertStocks(List<Purchase> purchases, Map<UUID, Integer> initial) {
    Map<UUID, Long> completedUnits =
        purchases.stream()
            .filter(purchase -> purchase.scenario() == Scenario.COMPLETED)
            .collect(Collectors.groupingBy(Purchase::product, Collectors.counting()));
    initial.forEach(
        (product, stock) ->
            assertThat(available(product))
                .as("stock final de " + product)
                .isEqualTo(stock - completedUnits.getOrDefault(product, 0L).intValue()));
  }

  private void assertClosedValues(Ledger ledger, List<UUID> sagas, Map<UUID, Integer> initial) {
    BigDecimal captured = ledger.capturedTotal(sagas);
    BigDecimal refunded = ledger.refundedTotal(sagas);
    assertThat(captured).isEqualByComparingTo("2800.00");
    assertThat(refunded).isEqualByComparingTo("800.00");
    assertThat(captured.subtract(refunded)).isEqualByComparingTo("2000.00");
    assertThat(ledger.capturedCount(sagas)).isEqualTo(40);
    assertThat(ledger.refundedCount(sagas)).isEqualTo(20);
    assertThat(initial.keySet().stream().mapToInt(this::available).sum()).isEqualTo(280);
    LOG.info("captured={} refunded={} net={}", captured, refunded, captured.subtract(refunded));
  }

  private Map<Scenario, Fixture> tableFixtures() {
    Map<Scenario, Fixture> fixtures = new LinkedHashMap<>();
    fixtures.put(Scenario.COMPLETED, fixture(Scenario.COMPLETED, UUID.randomUUID(), 100, 10));
    fixtures.put(
        Scenario.INSUFFICIENT_STOCK,
        fixture(Scenario.INSUFFICIENT_STOCK, UUID.randomUUID(), 100, 0));
    fixtures.put(
        Scenario.PAYMENT_DECLINED, fixture(Scenario.PAYMENT_DECLINED, UUID.randomUUID(), 20, 10));
    fixtures.put(
        Scenario.INVENTORY_TIMEOUT,
        fixture(Scenario.INVENTORY_TIMEOUT, UUID.randomUUID(), 100, 10));
    fixtures.put(
        Scenario.PAYMENT_TIMEOUT, fixture(Scenario.PAYMENT_TIMEOUT, UUID.randomUUID(), 40, 10));
    return fixtures;
  }

  private Map<Scenario, Fixture> batchFixtures() {
    UUID shared = UUID.randomUUID();
    Fixture success = fixture(Scenario.COMPLETED, shared, 100, 100);
    Fixture inventory = new Fixture(Scenario.INVENTORY_TIMEOUT, shared, 100, 100);
    Fixture declined = fixture(Scenario.PAYMENT_DECLINED, UUID.randomUUID(), 20, 100);
    Fixture payment = fixture(Scenario.PAYMENT_TIMEOUT, UUID.randomUUID(), 40, 100);
    Fixture insufficient = fixture(Scenario.INSUFFICIENT_STOCK, UUID.randomUUID(), 100, 0);
    return Map.of(
        Scenario.COMPLETED, success,
        Scenario.INVENTORY_TIMEOUT, inventory,
        Scenario.PAYMENT_DECLINED, declined,
        Scenario.PAYMENT_TIMEOUT, payment,
        Scenario.INSUFFICIENT_STOCK, insufficient);
  }

  private static Map<UUID, Integer> initialStocks(Map<Scenario, Fixture> fixtures) {
    Map<UUID, Integer> stocks = new HashMap<>();
    fixtures
        .values()
        .forEach(fixture -> stocks.putIfAbsent(fixture.product(), fixture.initialStock()));
    return stocks;
  }

  private static String reason(Scenario scenario) {
    return switch (scenario) {
      case INSUFFICIENT_STOCK -> "INSUFFICIENT_STOCK";
      case PAYMENT_DECLINED -> "PAYMENT_DECLINED";
      case INVENTORY_TIMEOUT -> "INVENTORY_TIMEOUT";
      case PAYMENT_TIMEOUT -> "PAYMENT_TIMEOUT";
      case COMPLETED -> throw new IllegalArgumentException("completed checkout has no failure");
    };
  }

  private static BigDecimal expectedCaptured(Scenario scenario, BigDecimal total) {
    return switch (scenario) {
      case COMPLETED, PAYMENT_TIMEOUT -> total;
      case INSUFFICIENT_STOCK, PAYMENT_DECLINED, INVENTORY_TIMEOUT -> new BigDecimal("0.00");
    };
  }

  private static BigDecimal expectedRefunded(Scenario scenario, BigDecimal total) {
    return scenario == Scenario.PAYMENT_TIMEOUT ? total : new BigDecimal("0.00");
  }

  private static long millis(long startedAt) {
    return (System.nanoTime() - startedAt) / 1_000_000L;
  }
}

package com.codeja.master_acdc.ordering;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import com.codeja.master_acdc.ordering.domain.model.OrderReadScope;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.invocation.InvocationOnMock;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.support.TransactionSynchronizationManager;

class OrderEventOutboxConcurrencyIT extends OrderEventSupport {
  private final CyclicBarrier reads = new CyclicBarrier(2);

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  @DisplayName("Concurrencia confirma una sola transición")
  void should_append_only_winning_transition_when_commands_compete(boolean refund)
      throws Exception {
    UUID id = refund ? paidOrder() : legacyPendingOrder();
    var previous = history(id);
    doAnswer(this::synchronizeRead).when(spiedOrders).findByIdAndCustomerId(id, customer);
    if (refund) {
      doAnswer(this::synchronizeRead)
          .when(spiedOrders)
          .findVisibleById(id, OrderReadScope.Global.INSTANCE);
    }
    clearInvocations(spiedOrderEvents, spiedInventory);
    var results = race(id, refund);
    assertThat(results)
        .extracting(result -> result.getResponse().getStatus())
        .containsExactlyInAnyOrder(200, 409);
    if (refund) {
      assertThat(results.get(1).getResponse().getStatus()).as("el reembolso gana").isEqualTo(200);
      assertWinner(id, previous, false);
      assertConflict(results.getFirst(), "order-not-cancellable");
    } else {
      assertWinner(id, previous, true);
      MvcResult conflict =
          results.stream()
              .filter(result -> result.getResponse().getStatus() == 409)
              .findFirst()
              .orElseThrow();
      assertConflict(conflict, "order-not-cancellable");
    }
  }

  private void assertWinner(UUID id, List<EventRow> previous, boolean cancelled) {
    var current = history(id);
    assertThat(current).hasSize(previous.size() + 1);
    if (!previous.isEmpty()) {
      assertThat(current).startsWith(previous.toArray(EventRow[]::new));
    }
    assertThat(current.getLast().type())
        .isEqualTo(cancelled ? "order.cancelled.v1" : "order.refunded.v1");
    assertThat(current.getLast().version()).isEqualTo(versionOf(id));
    assertThat(stock()).isEqualTo(cancelled ? 10 : 8);
    verify(spiedOrderEvents, times(1)).publish(any());
    if (cancelled) {
      verify(spiedInventory, times(1)).release(any());
    } else {
      verify(spiedInventory, never()).release(any());
    }
  }

  private void assertConflict(MvcResult result, String conflict) throws Exception {
    assertThat(JSON.readTree(result.getResponse().getContentAsString()).path("type").asText())
        .isEqualTo("https://api.master-acdc.dev/problems/" + conflict);
  }

  private int versionOf(UUID id) {
    return jdbc.queryForObject("select version from orders where id = ?", Integer.class, id);
  }

  private UUID legacyPendingOrder() {
    UUID id = UUID.randomUUID();
    jdbc.update("insert into orders(id,customer_id,status) values (?,?,'PENDING')", id, customer);
    jdbc.update(
        "insert into order_lines(order_id,product_id,quantity) values (?,?,2)", id, product);
    jdbc.update("update stock set available = 8 where product_id = ?", product);
    return id;
  }

  private UUID paidOrder() {
    UUID id = UUID.randomUUID();
    jdbc.update("insert into orders(id,customer_id,status) values (?,?,'PAID')", id, customer);
    jdbc.update(
        "insert into order_lines(order_id,product_id,quantity) values (?,?,2)", id, product);
    jdbc.update("update stock set available = 8 where product_id = ?", product);
    return id;
  }

  private Object synchronizeRead(InvocationOnMock call) throws Throwable {
    Object result = call.callRealMethod();
    assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isTrue();
    reads.await(15, SECONDS);
    return result;
  }

  private List<MvcResult> race(UUID id, boolean refund) throws Exception {
    try (var executor = Executors.newFixedThreadPool(2)) {
      var first = executor.submit(() -> command(id, "cancellation").andReturn());
      var second =
          executor.submit(() -> command(id, refund ? "refund" : "cancellation").andReturn());
      return List.of(first.get(30, SECONDS), second.get(30, SECONDS));
    }
  }
}

package com.codeja.master_acdc.ordering.infrastructure.adapters.out.events;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.codeja.master_acdc.ordering.domain.checkout.CheckoutData;
import com.codeja.master_acdc.ordering.domain.checkout.CheckoutPolicy;
import com.codeja.master_acdc.ordering.domain.checkout.CheckoutSaga;
import com.codeja.master_acdc.ordering.domain.model.OrderLine;
import com.codeja.master_acdc.ordering.infrastructure.tracing.TraceContext;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.Currency;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.json.JsonMapper;

class CheckoutEventsOutboxAdapterTest {
  private static final Instant AT = Instant.parse("2026-12-07T10:15:30Z");
  private static final JsonMapper JSON = JsonMapper.builder().build();
  private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
  private final CheckoutEventsOutboxAdapter adapter =
      new CheckoutEventsOutboxAdapter(jdbc, TraceContext.noop());

  @Test
  void should_write_one_row_per_accepted_step_when_checkout_starts() {
    var saga = saga();
    stubObservedVersion(1);
    adapter.publish(saga.pullEvents(), 4);
    Object[] first = insertedRows(1).getFirst();
    assertThat(first[0]).isEqualTo(saga.orderId());
    assertThat(first[1]).isEqualTo(1);
    assertThat(first[2]).isEqualTo("order.checkout-progressed.v2");
    assertThat(JSON.readTree((String) first[3]).path("sagaVersion").asInt()).isEqualTo(4);
  }

  @Test
  void should_reuse_inserted_event_identity_when_message_is_written() {
    stubObservedVersion(2);
    adapter.publish(saga().pullEvents(), 3);
    Object[] row = insertedRows(1).getFirst();
    assertThat(row[5]).isInstanceOf(UUID.class);
    assertThat(JSON.readTree((String) row[6]).path("eventId").asText())
        .isEqualTo(row[5].toString());
  }

  @Test
  void should_do_nothing_when_batch_has_no_events() {
    adapter.publish(List.of(), 1);
    verify(jdbc, never()).update(contains("insert into outbox_event"), any(Object[].class));
    verify(jdbc, never()).queryForList(anyString(), eq(Integer.class), any());
  }

  @Test
  void should_reject_absent_order_when_version_is_observed() {
    when(jdbc.queryForList(anyString(), eq(Integer.class), any())).thenReturn(List.of());
    assertThatThrownBy(() -> adapter.publish(saga().pullEvents(), 1))
        .isInstanceOf(IllegalArgumentException.class);
    verify(jdbc, never()).update(contains("insert into outbox_event"), any(Object[].class));
  }

  private void stubObservedVersion(int version) {
    when(jdbc.queryForList(anyString(), eq(Integer.class), any())).thenReturn(List.of(version));
  }

  private List<Object[]> insertedRows(int expected) {
    var captor = ArgumentCaptor.forClass(Object[].class);
    verify(jdbc, org.mockito.Mockito.times(expected))
        .update(contains("insert into outbox_event"), captor.capture());
    return captor.getAllValues();
  }

  private static CheckoutSaga saga() {
    UUID id = UUID.fromString("1f0a0fbb-2f6a-4b6e-9b42-6f6c2b8f5c11");
    return CheckoutSaga.place(
        new CheckoutData(
            id,
            id,
            List.of(new OrderLine(UUID.randomUUID(), 1)),
            new BigDecimal("25.30"),
            Currency.getInstance("COP")),
        new CheckoutPolicy(
            Duration.ofSeconds(10),
            Duration.ofSeconds(30),
            Duration.ofSeconds(30),
            Duration.ofSeconds(10),
            Duration.ofSeconds(30)),
        AT);
  }
}

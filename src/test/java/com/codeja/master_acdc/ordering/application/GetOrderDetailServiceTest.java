package com.codeja.master_acdc.ordering.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.codeja.master_acdc.ordering.application.port.OrderDetailWithNames;
import com.codeja.master_acdc.ordering.application.port.OrderDetailsQuery;
import com.codeja.master_acdc.ordering.domain.exception.OrderNotFoundException;
import com.codeja.master_acdc.ordering.domain.model.OrderReadScope;
import com.codeja.master_acdc.ordering.domain.model.OrderStatus;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class GetOrderDetailServiceTest {
  private final OrderDetailsQuery orders = mock(OrderDetailsQuery.class);
  private final GetOrderDetailService service = new GetOrderDetailService(orders);
  private final UUID id = UUID.randomUUID();
  private final OrderReadScope scope = new OrderReadScope.Own(UUID.randomUUID());

  @Test
  void should_return_snapshot_when_requested_version_is_reached() {
    var detail =
        new OrderDetailWithNames(
            id,
            OrderStatus.PAID,
            List.of(new OrderDetailWithNames.Line(UUID.randomUUID(), 2, "Capturado")),
            new OrderDetailWithNames.Metadata(3, true, java.util.Optional.empty()));
    when(orders.findVisibleById(id, scope)).thenReturn(Optional.of(detail));
    assertThat(service.get(id, scope, null)).isEqualTo(detail);
    assertThat(service.get(id, scope, "3")).isEqualTo(detail);
    assertThatThrownBy(() -> service.get(id, scope, "4"))
        .isInstanceOf(OrderProjectionPendingException.class);
  }

  @Test
  void should_hide_missing_order_when_minimum_version_is_absent() {
    assertThatThrownBy(() -> service.get(id, scope, null))
        .isInstanceOf(OrderNotFoundException.class);
  }

  @Test
  void should_request_retry_when_view_is_missing_and_minimum_is_present() {
    assertThatThrownBy(() -> service.get(id, scope, "1"))
        .isInstanceOf(OrderProjectionPendingException.class);
    assertThatThrownBy(() -> service.get(id, OrderReadScope.Global.INSTANCE, "2147483647"))
        .isInstanceOf(OrderProjectionPendingException.class);
  }

  @Test
  void should_hide_foreign_owner_when_minimum_version_is_requested() {
    when(orders.findOwner(id)).thenReturn(Optional.of(UUID.randomUUID()));
    assertThatThrownBy(() -> service.get(id, scope, "3"))
        .isInstanceOf(OrderNotFoundException.class);
  }

  @Test
  void should_skip_queries_when_id_or_scope_is_invalid() {
    assertThatThrownBy(() -> service.get(null, scope, "3"))
        .isInstanceOf(OrderNotFoundException.class);
    assertThatThrownBy(() -> service.get(id, OrderReadScope.None.INSTANCE, "3"))
        .isInstanceOf(OrderNotFoundException.class);
    verifyNoInteractions(orders);
  }

  @ParameterizedTest
  @ValueSource(strings = {"0", "-1", "1.5", "abc", "", " ", "2147483648"})
  void should_reject_invalid_minimum_when_query_is_requested(String minimum) {
    assertThatThrownBy(() -> service.get(id, scope, minimum))
        .isInstanceOf(InvalidOrderMinVersionException.class);
    verifyNoInteractions(orders);
  }
}

package com.codeja.master_acdc.ordering.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.codeja.master_acdc.ordering.application.port.GetOrderUseCase;
import com.codeja.master_acdc.ordering.application.port.OrderDetail;
import com.codeja.master_acdc.ordering.domain.exception.OrderNotFoundException;
import com.codeja.master_acdc.ordering.domain.model.OrderLine;
import com.codeja.master_acdc.ordering.domain.model.OrderStatus;
import com.codeja.master_acdc.ordering.domain.port.FindProductNames;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class GetOrderDetailServiceTest {
  private final GetOrderUseCase orders = mock(GetOrderUseCase.class);
  private final FindProductNames products = mock(FindProductNames.class);
  private final GetOrderDetailService service = new GetOrderDetailService(orders, products);

  @Test
  @DisplayName("Detalle con nombres actuales y degradación")
  void should_return_names_and_availability_when_catalog_responds_or_fails() {
    UUID id = UUID.randomUUID();
    UUID product = UUID.randomUUID();
    var order = new OrderDetail(id, OrderStatus.PENDING, List.of(new OrderLine(product, 2)), 1);
    when(orders.get(any(), any())).thenReturn(order);
    when(products.findByIds(List.of(product)))
        .thenReturn(Optional.of(Map.of(product, "Nombre")), Optional.empty());
    assertThat(service.get(id).names()).containsEntry(product, "Nombre");
    var unavailable = service.get(id);
    assertThat(unavailable.catalogAvailable()).isFalse();
    assertThat(unavailable.names()).isEmpty();
  }

  @Test
  @DisplayName("No consulta Catálogo si el pedido es invisible")
  void should_skip_catalog_when_order_is_not_visible() {
    UUID id = UUID.randomUUID();
    when(orders.get(any(), any())).thenThrow(new OrderNotFoundException(id));
    assertThatThrownBy(() -> service.get(id)).isInstanceOf(OrderNotFoundException.class);
    verifyNoInteractions(products);
  }
}

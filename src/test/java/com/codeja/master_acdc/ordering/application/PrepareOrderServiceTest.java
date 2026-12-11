package com.codeja.master_acdc.ordering.application;

import static com.codeja.master_acdc.ordering.OrderFixtures.CLOCK;
import static com.codeja.master_acdc.ordering.OrderFixtures.NOW;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.then;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

import com.codeja.master_acdc.ordering.application.port.OrderDetail;
import com.codeja.master_acdc.ordering.application.port.PlaceOrderCommand;
import com.codeja.master_acdc.ordering.application.port.PlacePreparedOrderUseCase;
import com.codeja.master_acdc.ordering.application.port.PreparedOrder;
import com.codeja.master_acdc.ordering.domain.exception.DuplicateProductException;
import com.codeja.master_acdc.ordering.domain.exception.EmptyOrderException;
import com.codeja.master_acdc.ordering.domain.exception.InvalidOrderException;
import com.codeja.master_acdc.ordering.domain.exception.InvalidQuantityException;
import com.codeja.master_acdc.ordering.domain.exception.PaymentPriceUnavailableException;
import com.codeja.master_acdc.ordering.domain.model.OrderAmount;
import com.codeja.master_acdc.ordering.domain.model.OrderLine;
import com.codeja.master_acdc.ordering.domain.model.OrderStatus;
import com.codeja.master_acdc.ordering.domain.model.RequestedOrderLine;
import com.codeja.master_acdc.ordering.domain.port.FindCustomerName;
import com.codeja.master_acdc.ordering.domain.port.FindProductNames;
import com.codeja.master_acdc.ordering.domain.port.OrderAmountCalculator;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class PrepareOrderServiceTest {
  private static final UUID CUSTOMER = UUID.randomUUID();
  private static final UUID A = UUID.randomUUID();
  private static final UUID B = UUID.randomUUID();
  private final PlacePreparedOrderUseCase placement = mock(PlacePreparedOrderUseCase.class);
  private final FindProductNames products = mock(FindProductNames.class);
  private final FindCustomerName customers = mock(FindCustomerName.class);
  private final OrderAmountCalculator amounts = mock(OrderAmountCalculator.class);
  private final PrepareOrderService service =
      new PrepareOrderService(placement, products, customers, CLOCK, amounts);

  @Test
  void should_fix_amount_before_names_when_preparing_order() {
    var lines = List.of(new OrderLine(A, 1), new OrderLine(B, 2));
    given(amounts.calculate(lines)).willReturn(new OrderAmount(new BigDecimal("300.00"), false));
    given(products.findByIds(List.of(A, B))).willReturn(Optional.of(Map.of(A, "Producto")));
    given(customers.findById(CUSTOMER)).willReturn(Optional.of("Cliente"));
    var expected = new OrderDetail(UUID.randomUUID(), OrderStatus.PENDING, lines, 1, false);
    given(placement.create(any())).willReturn(expected);

    assertThat(service.create(command())).isEqualTo(expected);

    var prepared = prepared();
    assertThat(prepared.customerId()).isEqualTo(CUSTOMER);
    assertThat(prepared.lines()).containsExactlyElementsOf(lines);
    assertThat(prepared.total()).isEqualByComparingTo("300.00");
    assertThat(prepared.pricesFromCache()).isFalse();
    assertThat(prepared.currency().getCurrencyCode()).isEqualTo("COP");
    assertThat(prepared.creation().customerName()).isEqualTo("Cliente");
    assertThat(prepared.creation().placedAt()).isEqualTo(NOW);
    assertThat(prepared.creation().productNames()).containsExactlyEntriesOf(Map.of(A, "Producto"));
    var sequence = org.mockito.Mockito.inOrder(amounts, products, customers, placement);
    sequence.verify(amounts).calculate(lines);
    sequence.verify(products).findByIds(List.of(A, B));
    sequence.verify(customers).findById(CUSTOMER);
    sequence.verify(placement).create(any());
  }

  @Test
  void should_mark_prices_from_cache_when_catalog_falls_back() {
    given(amounts.calculate(any())).willReturn(new OrderAmount(new BigDecimal("300.00"), true));
    given(products.findByIds(any())).willReturn(Optional.empty());
    given(customers.findById(CUSTOMER)).willReturn(Optional.empty());

    service.create(command());

    assertThat(prepared().pricesFromCache()).isTrue();
  }

  @Test
  void should_allow_missing_names_when_prices_are_available() {
    given(amounts.calculate(any())).willReturn(new OrderAmount(new BigDecimal("300.00"), false));
    given(products.findByIds(any())).willReturn(Optional.empty());
    given(customers.findById(CUSTOMER)).willReturn(Optional.empty());

    service.create(command());

    var prepared = prepared();
    assertThat(prepared.creation().customerName()).isNull();
    assertThat(prepared.creation().productNames()).isEmpty();
    assertThat(prepared.total()).isEqualByComparingTo("300.00");
    assertThat(prepared.lines()).containsExactly(new OrderLine(A, 1), new OrderLine(B, 2));
    assertThatThrownBy(() -> prepared.lines().clear())
        .isInstanceOf(UnsupportedOperationException.class);
  }

  @Test
  void should_stop_before_names_and_writes_when_prices_are_missing() {
    given(amounts.calculate(any())).willThrow(new PaymentPriceUnavailableException());

    assertThatThrownBy(() -> service.create(command()))
        .isInstanceOf(PaymentPriceUnavailableException.class);
    verifyNoInteractions(products, customers, placement);
  }

  @Test
  void should_validate_before_lookups_when_request_is_invalid() {
    assertThatThrownBy(() -> service.create(new PlaceOrderCommand(null, command().lines())))
        .isInstanceOf(InvalidOrderException.class);
    assertThatThrownBy(() -> service.create(new PlaceOrderCommand(CUSTOMER, List.of())))
        .isInstanceOf(EmptyOrderException.class);
    assertThatThrownBy(
            () ->
                service.create(
                    new PlaceOrderCommand(CUSTOMER, List.of(new RequestedOrderLine(A, 0)))))
        .isInstanceOf(InvalidQuantityException.class);
    assertThatThrownBy(
            () ->
                service.create(
                    new PlaceOrderCommand(
                        CUSTOMER,
                        List.of(new RequestedOrderLine(A, 1), new RequestedOrderLine(A, 2)))))
        .isInstanceOf(DuplicateProductException.class);
    verifyNoInteractions(amounts, products, customers, placement);
  }

  private PlaceOrderCommand command() {
    return new PlaceOrderCommand(
        CUSTOMER, List.of(new RequestedOrderLine(A, 1), new RequestedOrderLine(B, 2)));
  }

  private PreparedOrder prepared() {
    var captor = ArgumentCaptor.forClass(PreparedOrder.class);
    then(placement).should().create(captor.capture());
    return captor.getValue();
  }
}

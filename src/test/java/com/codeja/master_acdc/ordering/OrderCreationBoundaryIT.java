package com.codeja.master_acdc.ordering;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;

import com.codeja.master_acdc.ordering.application.PrepareOrderService;
import com.codeja.master_acdc.ordering.application.port.PlaceOrderCommand;
import com.codeja.master_acdc.ordering.application.port.PlacePreparedOrderUseCase;
import com.codeja.master_acdc.ordering.domain.model.RequestedOrderLine;
import com.codeja.master_acdc.ordering.domain.port.FindCustomerName;
import com.codeja.master_acdc.ordering.domain.port.FindProductNames;
import com.codeja.master_acdc.ordering.domain.port.OrderAmountCalculator;
import java.time.Clock;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.transaction.support.TransactionSynchronizationManager;

class OrderCreationBoundaryIT extends OrderEventSupport {
  @Autowired private PlacePreparedOrderUseCase placement;
  @Autowired private FindProductNames products;
  @Autowired private FindCustomerName customers;
  @Autowired private Clock clock;
  @Autowired private OrderAmountCalculator amounts;
  @Autowired private JwtDecoder decoder;

  @AfterEach
  void clearAuthentication() {
    SecurityContextHolder.clearContext();
  }

  @Test
  @DisplayName(
      "La creación consulta precios y nombres sin transacción e inicia la SAGA dentro de ella")
  void should_separate_remote_lookup_from_transaction_when_creating() {
    SecurityContextHolder.getContext()
        .setAuthentication(
            new JwtAuthenticationToken(decoder.decode(owner.substring(7)), List.of()));
    var checked = new AtomicBoolean();
    FindProductNames checkedProducts =
        ids -> {
          assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
          checked.set(true);
          return products.findByIds(ids);
        };
    doAnswer(
            call -> {
              assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isTrue();
              return call.callRealMethod();
            })
        .when(spiedCheckoutCommands)
        .enqueue(any());
    OrderAmountCalculator checkedAmounts =
        lines -> {
          assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
          return amounts.calculate(lines);
        };
    var service =
        new PrepareOrderService(placement, checkedProducts, customers, clock, checkedAmounts);
    var result =
        service.create(
            new PlaceOrderCommand(customer, List.of(new RequestedOrderLine(product, 2))));
    assertThat(checked).isTrue();
    assertThat(stock()).isEqualTo(10);
    assertThat(spiedCheckoutSagas.loadByOrderId(result.id())).isPresent();
    assertHistory(result.id(), "placed");
  }
}

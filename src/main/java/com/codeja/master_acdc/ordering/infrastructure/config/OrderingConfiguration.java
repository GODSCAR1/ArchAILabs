package com.codeja.master_acdc.ordering.infrastructure.config;

import com.codeja.master_acdc.inventory.api.InventoryFacade;
import com.codeja.master_acdc.ordering.api.CurrentOrderActor;
import com.codeja.master_acdc.ordering.application.CancelOrderService;
import com.codeja.master_acdc.ordering.application.CreateOrderService;
import com.codeja.master_acdc.ordering.application.GetOrderDetailService;
import com.codeja.master_acdc.ordering.application.GetOrderService;
import com.codeja.master_acdc.ordering.application.ListOrdersByStatusService;
import com.codeja.master_acdc.ordering.application.OrderPaymentPhasesService;
import com.codeja.master_acdc.ordering.application.PrepareOrderService;
import com.codeja.master_acdc.ordering.application.RefundOrderService;
import com.codeja.master_acdc.ordering.application.port.CancelOrderUseCase;
import com.codeja.master_acdc.ordering.application.port.CreateOrderUseCase;
import com.codeja.master_acdc.ordering.application.port.GetOrderDetailUseCase;
import com.codeja.master_acdc.ordering.application.port.GetOrderUseCase;
import com.codeja.master_acdc.ordering.application.port.ListOrdersByStatusUseCase;
import com.codeja.master_acdc.ordering.application.port.OrderPaymentPhasesUseCase;
import com.codeja.master_acdc.ordering.application.port.PlacePreparedOrderUseCase;
import com.codeja.master_acdc.ordering.application.port.RefundOrderUseCase;
import com.codeja.master_acdc.ordering.domain.port.FindCustomerName;
import com.codeja.master_acdc.ordering.domain.port.FindProductNames;
import com.codeja.master_acdc.ordering.domain.port.OrderAmountCalculator;
import com.codeja.master_acdc.ordering.domain.port.OrderPayments;
import com.codeja.master_acdc.ordering.domain.port.OrderRepository;
import com.codeja.master_acdc.ordering.domain.port.OrderSummaryQuery;
import com.codeja.master_acdc.ordering.domain.port.PublishOrderEvents;
import com.codeja.master_acdc.ordering.domain.port.StockReserver;
import com.codeja.master_acdc.ordering.infrastructure.adapters.in.web.AuthorizedCancelOrderUseCase;
import com.codeja.master_acdc.ordering.infrastructure.adapters.in.web.AuthorizedCreateOrderUseCase;
import com.codeja.master_acdc.ordering.infrastructure.adapters.in.web.AuthorizedGetOrderUseCase;
import com.codeja.master_acdc.ordering.infrastructure.adapters.in.web.AuthorizedListOrdersByStatusUseCase;
import com.codeja.master_acdc.ordering.infrastructure.adapters.in.web.AuthorizedRefundOrderUseCase;
import com.codeja.master_acdc.ordering.infrastructure.adapters.in.web.OrderActorResolver;
import com.codeja.master_acdc.ordering.infrastructure.adapters.out.catalog.CatalogClient;
import com.codeja.master_acdc.ordering.infrastructure.adapters.out.catalog.CatalogOrderAmountCalculator;
import com.codeja.master_acdc.ordering.infrastructure.adapters.out.catalog.CatalogProductNamesAdapter;
import com.codeja.master_acdc.ordering.infrastructure.adapters.out.catalog.CatalogProductsClient;
import com.codeja.master_acdc.ordering.infrastructure.adapters.out.events.OrderEventsAdapter;
import com.codeja.master_acdc.ordering.infrastructure.adapters.out.inventory.OrderCancelledListener;
import com.codeja.master_acdc.ordering.infrastructure.adapters.out.inventory.StockReserverAdapter;
import com.codeja.master_acdc.ordering.infrastructure.adapters.out.persistence.CustomerNameJdbcAdapter;
import com.codeja.master_acdc.ordering.infrastructure.adapters.out.persistence.OrderJpaRepository;
import com.codeja.master_acdc.ordering.infrastructure.adapters.out.persistence.OrderPaymentJdbcAdapter;
import com.codeja.master_acdc.ordering.infrastructure.adapters.out.persistence.OrderRepositoryAdapter;
import com.codeja.master_acdc.ordering.infrastructure.adapters.out.persistence.OrderSummaryQueryAdapter;
import com.codeja.master_acdc.pricing.domain.model.OrderPricing;
import java.math.BigDecimal;
import java.time.Clock;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.client.support.RestClientHttpServiceGroupConfigurer;
import org.springframework.web.service.registry.ImportHttpServices;

@Configuration
@ImportHttpServices(
    group = "catalog",
    types = {CatalogClient.class, CatalogProductsClient.class})
public class OrderingConfiguration {
  @Bean
  RestClientHttpServiceGroupConfigurer catalogBearerConfigurer() {
    return groups ->
        groups
            .filterByName("catalog")
            .forEachClient(
                (group, client) ->
                    client.requestInterceptor(
                        (request, body, execution) -> {
                          var authentication =
                              SecurityContextHolder.getContext().getAuthentication();
                          if (!(authentication instanceof JwtAuthenticationToken jwt)
                              || !jwt.isAuthenticated()) {
                            throw new IllegalStateException("Authenticated user JWT is required");
                          }
                          request.getHeaders().setBearerAuth(jwt.getToken().getTokenValue());
                          return execution.execute(request, body);
                        }));
  }

  @Bean
  public OrderPayments orderPayments(JdbcTemplate jdbc) {
    return new OrderPaymentJdbcAdapter(jdbc);
  }

  @Bean
  public OrderPaymentPhasesUseCase orderPaymentPhases(
      OrderRepository orders,
      OrderPayments payments,
      PublishOrderEvents events,
      Clock clock,
      PlatformTransactionManager manager) {
    return new TransactionalOrderPaymentPhases(
        new OrderPaymentPhasesService(orders, payments, events, clock),
        new TransactionTemplate(manager));
  }

  @Bean
  public FindCustomerName findCustomerName(JdbcTemplate jdbc) {
    return new CustomerNameJdbcAdapter(jdbc);
  }

  @Bean
  public OrderAmountCalculator orderAmountCalculator(CatalogClient prices, Clock clock) {
    return new CatalogOrderAmountCalculator(prices, new OrderPricing(clock, BigDecimal.ZERO));
  }

  @Bean
  public FindProductNames findProductNames(CatalogProductsClient client) {
    return new CatalogProductNamesAdapter(client);
  }

  @Bean
  public GetOrderDetailUseCase getOrderDetailUseCase(
      GetOrderUseCase orders, FindProductNames products) {
    return new GetOrderDetailService(orders, products);
  }

  @Bean
  public RefundOrderUseCase refundOrderUseCase(
      OrderRepository repository,
      PlatformTransactionManager manager,
      OrderActorResolver actor,
      PublishOrderEvents events,
      Clock clock) {
    var service = new RefundOrderService(repository, events, clock);
    var transactions = new TransactionTemplate(manager);
    RefundOrderUseCase transactional = id -> transactions.execute(status -> service.refund(id));
    return new AuthorizedRefundOrderUseCase(transactional, actor);
  }

  @Bean
  public OrderActorResolver orderActorResolver(CurrentOrderActor actor) {
    return new OrderActorResolver(actor);
  }

  @Bean
  public GetOrderUseCase getOrderUseCase(
      OrderRepository repository, PlatformTransactionManager manager, OrderActorResolver actor) {
    var service = new GetOrderService(repository);
    var transactions = new TransactionTemplate(manager);
    transactions.setReadOnly(true);
    GetOrderUseCase transactional =
        (id, scope) -> transactions.execute(status -> service.get(id, scope));
    return new AuthorizedGetOrderUseCase(transactional, actor);
  }

  @Bean
  public OrderRepository orderRepository(OrderJpaRepository orderJpaRepository) {
    return new OrderRepositoryAdapter(orderJpaRepository);
  }

  @Bean
  public OrderSummaryQuery orderSummaryQuery(jakarta.persistence.EntityManager entityManager) {
    return new OrderSummaryQueryAdapter(entityManager);
  }

  @Bean
  public ListOrdersByStatusUseCase listOrdersByStatusUseCase(
      OrderSummaryQuery orderSummaryQuery,
      PlatformTransactionManager transactionManager,
      OrderActorResolver actor) {
    ListOrdersByStatusService delegate = new ListOrdersByStatusService(orderSummaryQuery);
    TransactionTemplate transactionTemplate = new TransactionTemplate(transactionManager);
    transactionTemplate.setReadOnly(true);
    ListOrdersByStatusUseCase transactional =
        criteria -> transactionTemplate.execute(transaction -> delegate.list(criteria));
    return new AuthorizedListOrdersByStatusUseCase(transactional, actor);
  }

  @Bean
  public StockReserver stockReserver(InventoryFacade inventoryFacade) {
    return new StockReserverAdapter(inventoryFacade);
  }

  @Bean
  public PublishOrderEvents orderEvents(
      ApplicationEventPublisher applicationEventPublisher, JdbcTemplate jdbc) {
    return new OrderEventsAdapter(applicationEventPublisher, jdbc);
  }

  @Bean
  public OrderCancelledListener orderCancelledListener(InventoryFacade inventoryFacade) {
    return new OrderCancelledListener(inventoryFacade);
  }

  /**
   * Envuelve el caso de uso en una transacción propia: la reserva de inventario (propagación
   * REQUIRED) se une a ella, de modo que pedido y stock se confirman o revierten juntos.
   */
  @Bean
  public PlacePreparedOrderUseCase placePreparedOrderUseCase(
      OrderRepository orderRepository,
      StockReserver stockReserver,
      PlatformTransactionManager transactionManager,
      PublishOrderEvents events) {
    CreateOrderService delegate = new CreateOrderService(orderRepository, stockReserver, events);
    TransactionTemplate transactionTemplate = new TransactionTemplate(transactionManager);
    return command -> transactionTemplate.execute(status -> delegate.create(command));
  }

  @Bean
  public CreateOrderUseCase createOrderUseCase(
      PlacePreparedOrderUseCase placement,
      FindProductNames products,
      FindCustomerName customers,
      Clock clock,
      OrderActorResolver actor) {
    return new AuthorizedCreateOrderUseCase(
        new PrepareOrderService(placement, products, customers, clock), actor);
  }

  @Bean
  public CancelOrderUseCase cancelOrderUseCase(
      OrderRepository orderRepository,
      PublishOrderEvents orderEvents,
      PlatformTransactionManager transactionManager,
      OrderActorResolver actor,
      Clock clock) {
    CancelOrderService delegate = new CancelOrderService(orderRepository, orderEvents, clock);
    TransactionTemplate transactionTemplate = new TransactionTemplate(transactionManager);
    CancelOrderUseCase transactional =
        command -> transactionTemplate.execute(status -> delegate.cancel(command));
    return new AuthorizedCancelOrderUseCase(transactional, actor);
  }
}

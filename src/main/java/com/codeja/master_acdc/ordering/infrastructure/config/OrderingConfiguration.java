package com.codeja.master_acdc.ordering.infrastructure.config;

import com.codeja.master_acdc.inventory.api.InventoryFacade;
import com.codeja.master_acdc.ordering.api.CurrentOrderActor;
import com.codeja.master_acdc.ordering.application.CancelOrderService;
import com.codeja.master_acdc.ordering.application.CreateOrderService;
import com.codeja.master_acdc.ordering.application.GetOrderDetailService;
import com.codeja.master_acdc.ordering.application.GetOrderSupportService;
import com.codeja.master_acdc.ordering.application.ListOrdersByStatusService;
import com.codeja.master_acdc.ordering.application.PrepareOrderService;
import com.codeja.master_acdc.ordering.application.RefundOrderService;
import com.codeja.master_acdc.ordering.application.port.CancelOrderUseCase;
import com.codeja.master_acdc.ordering.application.port.CreateOrderUseCase;
import com.codeja.master_acdc.ordering.application.port.GetOrderDetailUseCase;
import com.codeja.master_acdc.ordering.application.port.GetOrderSupportUseCase;
import com.codeja.master_acdc.ordering.application.port.ListOrdersByStatusUseCase;
import com.codeja.master_acdc.ordering.application.port.OrderDetailsQuery;
import com.codeja.master_acdc.ordering.application.port.OrderSummaryQuery;
import com.codeja.master_acdc.ordering.application.port.OrderSupportQuery;
import com.codeja.master_acdc.ordering.application.port.PlacePreparedOrderUseCase;
import com.codeja.master_acdc.ordering.application.port.RefundOrderUseCase;
import com.codeja.master_acdc.ordering.application.port.StartCheckoutUseCase;
import com.codeja.master_acdc.ordering.domain.port.CheckoutSagaStore;
import com.codeja.master_acdc.ordering.domain.port.FindCustomerName;
import com.codeja.master_acdc.ordering.domain.port.FindProductNames;
import com.codeja.master_acdc.ordering.domain.port.OrderAmountCalculator;
import com.codeja.master_acdc.ordering.domain.port.OrderRepository;
import com.codeja.master_acdc.ordering.domain.port.PublishCheckoutEvents;
import com.codeja.master_acdc.ordering.domain.port.PublishOrderEvents;
import com.codeja.master_acdc.ordering.infrastructure.adapters.in.web.AuthorizedCancelOrderUseCase;
import com.codeja.master_acdc.ordering.infrastructure.adapters.in.web.AuthorizedCreateOrderUseCase;
import com.codeja.master_acdc.ordering.infrastructure.adapters.in.web.AuthorizedGetOrderDetailUseCase;
import com.codeja.master_acdc.ordering.infrastructure.adapters.in.web.AuthorizedGetOrderSupportUseCase;
import com.codeja.master_acdc.ordering.infrastructure.adapters.in.web.AuthorizedListOrdersByStatusUseCase;
import com.codeja.master_acdc.ordering.infrastructure.adapters.in.web.AuthorizedRefundOrderUseCase;
import com.codeja.master_acdc.ordering.infrastructure.adapters.in.web.BulkheadCreateOrderUseCase;
import com.codeja.master_acdc.ordering.infrastructure.adapters.in.web.OrderActorResolver;
import com.codeja.master_acdc.ordering.infrastructure.adapters.out.catalog.CatalogClient;
import com.codeja.master_acdc.ordering.infrastructure.adapters.out.catalog.CatalogOrderAmountCalculator;
import com.codeja.master_acdc.ordering.infrastructure.adapters.out.catalog.CatalogProductNamesAdapter;
import com.codeja.master_acdc.ordering.infrastructure.adapters.out.catalog.CatalogProductsClient;
import com.codeja.master_acdc.ordering.infrastructure.adapters.out.events.CheckoutEventsOutboxAdapter;
import com.codeja.master_acdc.ordering.infrastructure.adapters.out.events.OrderEventsAdapter;
import com.codeja.master_acdc.ordering.infrastructure.adapters.out.inventory.OrderCancelledListener;
import com.codeja.master_acdc.ordering.infrastructure.adapters.out.persistence.CustomerNameJdbcAdapter;
import com.codeja.master_acdc.ordering.infrastructure.adapters.out.persistence.OrderJpaRepository;
import com.codeja.master_acdc.ordering.infrastructure.adapters.out.persistence.OrderRepositoryAdapter;
import com.codeja.master_acdc.ordering.infrastructure.tracing.TraceContext;
import com.codeja.master_acdc.pricing.domain.model.OrderPricing;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import io.github.resilience4j.bulkhead.BulkheadRegistry;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.micrometer.observation.ObservationRegistry;
import io.micrometer.tracing.Tracer;
import java.math.BigDecimal;
import java.time.Clock;
import java.util.UUID;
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
  private static final long MAX_KNOWN_PRICES = 10_000;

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
  public FindCustomerName findCustomerName(JdbcTemplate jdbc) {
    return new CustomerNameJdbcAdapter(jdbc);
  }

  @Bean
  public OrderAmountCalculator orderAmountCalculator(
      CatalogClient prices,
      Clock clock,
      Cache<UUID, CatalogOrderAmountCalculator.CachedPrice> lastKnownPrices,
      CircuitBreakerRegistry breakers) {
    return new CatalogOrderAmountCalculator(
        prices, new OrderPricing(clock, BigDecimal.ZERO), clock, lastKnownPrices, breakers);
  }

  /** Último precio conocido por producto (fallback de Catálogo); nunca decide stock. */
  @Bean
  public Cache<UUID, CatalogOrderAmountCalculator.CachedPrice> lastKnownPrices() {
    return Caffeine.newBuilder().maximumSize(MAX_KNOWN_PRICES).build();
  }

  @Bean
  public FindProductNames findProductNames(CatalogProductsClient client) {
    return new CatalogProductNamesAdapter(client);
  }

  @Bean
  public GetOrderDetailUseCase getOrderDetailUseCase(
      OrderDetailsQuery orders, OrderActorResolver actor) {
    return new AuthorizedGetOrderDetailUseCase(new GetOrderDetailService(orders), actor);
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
  public OrderRepository orderRepository(OrderJpaRepository orderJpaRepository) {
    return new OrderRepositoryAdapter(orderJpaRepository);
  }

  @Bean
  public ListOrdersByStatusUseCase listOrdersByStatusUseCase(
      OrderSummaryQuery orderSummaryQuery, OrderActorResolver actor) {
    ListOrdersByStatusService delegate = new ListOrdersByStatusService(orderSummaryQuery);
    return new AuthorizedListOrdersByStatusUseCase(delegate, actor);
  }

  @Bean
  public TraceContext orderingTraceContext(Tracer tracer, ObservationRegistry observations) {
    return new TraceContext(tracer, observations);
  }

  @Bean
  public PublishOrderEvents orderEvents(
      ApplicationEventPublisher applicationEventPublisher, JdbcTemplate jdbc, TraceContext trace) {
    return new OrderEventsAdapter(applicationEventPublisher, jdbc, trace);
  }

  @Bean
  public PublishCheckoutEvents publishCheckoutEvents(JdbcTemplate jdbc, TraceContext trace) {
    return new CheckoutEventsOutboxAdapter(jdbc, trace);
  }

  @Bean
  public GetOrderSupportUseCase getOrderSupportUseCase(OrderSupportQuery views) {
    return new AuthorizedGetOrderSupportUseCase(new GetOrderSupportService(views));
  }

  @Bean
  public OrderCancelledListener orderCancelledListener(InventoryFacade inventoryFacade) {
    return new OrderCancelledListener(inventoryFacade);
  }

  /** La creación y StartCheckout (REQUIRED) se confirman o revierten juntos. */
  @Bean
  public PlacePreparedOrderUseCase placePreparedOrderUseCase(
      OrderRepository orderRepository,
      StartCheckoutUseCase checkout,
      PlatformTransactionManager transactionManager,
      PublishOrderEvents events) {
    CreateOrderService delegate = new CreateOrderService(orderRepository, checkout, events);
    TransactionTemplate transactionTemplate = new TransactionTemplate(transactionManager);
    return new TransactionalPlacePreparedOrder(delegate, transactionTemplate);
  }

  @Bean
  OrderPreparation orderPreparation(
      FindProductNames products,
      FindCustomerName customers,
      OrderAmountCalculator amounts,
      Clock clock) {
    return new OrderPreparation(products, customers, amounts, clock);
  }

  @Bean
  public CreateOrderUseCase createOrderUseCase(
      PlacePreparedOrderUseCase placement,
      OrderPreparation preparation,
      OrderActorResolver actor,
      BulkheadRegistry bulkheads) {
    // El bulkhead va dentro de la autorización: solo las creaciones permitidas consumen cupo.
    return new AuthorizedCreateOrderUseCase(
        new BulkheadCreateOrderUseCase(
            new PrepareOrderService(
                placement,
                preparation.products(),
                preparation.customers(),
                preparation.clock(),
                preparation.amounts()),
            bulkheads.bulkhead("checkout")),
        actor);
  }

  @Bean
  CancellationDependencies cancellationDependencies(
      OrderRepository orders, PublishOrderEvents events, CheckoutSagaStore checkout) {
    return new CancellationDependencies(orders, events, checkout);
  }

  @Bean
  public CancelOrderUseCase cancelOrderUseCase(
      CancellationDependencies dependencies,
      PlatformTransactionManager transactionManager,
      OrderActorResolver actor,
      Clock clock) {
    CancelOrderService delegate =
        new CancelOrderService(
            dependencies.orders(), dependencies.events(), clock, dependencies.checkout());
    TransactionTemplate transactionTemplate = new TransactionTemplate(transactionManager);
    CancelOrderUseCase transactional =
        command -> transactionTemplate.execute(status -> delegate.cancel(command));
    return new AuthorizedCancelOrderUseCase(transactional, actor);
  }
}

record OrderPreparation(
    FindProductNames products,
    FindCustomerName customers,
    OrderAmountCalculator amounts,
    Clock clock) {}

record CancellationDependencies(
    OrderRepository orders, PublishOrderEvents events, CheckoutSagaStore checkout) {}

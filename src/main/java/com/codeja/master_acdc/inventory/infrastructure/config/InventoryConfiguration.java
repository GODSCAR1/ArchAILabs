package com.codeja.master_acdc.inventory.infrastructure.config;

import com.codeja.master_acdc.inventory.api.InventoryFacade;
import com.codeja.master_acdc.inventory.application.ReleaseStockService;
import com.codeja.master_acdc.inventory.application.ReserveProductStockService;
import com.codeja.master_acdc.inventory.application.port.ReleaseStockUseCase;
import com.codeja.master_acdc.inventory.application.port.ReserveProductStockUseCase;
import com.codeja.master_acdc.inventory.domain.port.StockRepository;
import com.codeja.master_acdc.inventory.domain.port.StockReservationRepository;
import com.codeja.master_acdc.inventory.infrastructure.adapters.in.web.AuthorizedReserveProductStockUseCase;
import com.codeja.master_acdc.inventory.infrastructure.adapters.out.persistence.StockJpaRepository;
import com.codeja.master_acdc.inventory.infrastructure.adapters.out.persistence.StockRepositoryAdapter;
import com.codeja.master_acdc.inventory.infrastructure.tracing.TraceContext;
import io.micrometer.observation.ObservationRegistry;
import io.micrometer.tracing.Tracer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@Configuration
public class InventoryConfiguration {

  @Bean
  public TraceContext inventoryTraceContext(Tracer tracer, ObservationRegistry observations) {
    return new TraceContext(tracer, observations);
  }

  /**
   * Un solo adaptador para los dos puertos de stock (StockRepository y StockReservationRepository):
   * dos beans de la misma clase rompen cualquier inyección por tipo concreto.
   */
  @Bean
  public StockRepositoryAdapter stockRepository(
      StockJpaRepository stockJpaRepository, JdbcTemplate jdbc, TraceContext trace) {
    return new StockRepositoryAdapter(stockJpaRepository, jdbc, trace);
  }

  @Bean
  public ReserveProductStockUseCase reserveProductStockUseCase(
      StockReservationRepository stockRepository, PlatformTransactionManager transactionManager) {
    ReserveProductStockService delegate = new ReserveProductStockService(stockRepository);
    TransactionTemplate transactionTemplate = new TransactionTemplate(transactionManager);
    ReserveProductStockUseCase transactional =
        (productId, units) ->
            transactionTemplate.execute(status -> delegate.reserve(productId, units));
    return new AuthorizedReserveProductStockUseCase(transactional);
  }

  @Bean
  public ReleaseStockUseCase releaseStockUseCase(
      StockRepository stockRepository, PlatformTransactionManager transactionManager) {
    ReleaseStockUseCase delegate = new ReleaseStockService(stockRepository);
    TransactionTemplate transactions = new TransactionTemplate(transactionManager);
    return lines -> transactions.executeWithoutResult(status -> delegate.release(lines));
  }

  @Bean
  public InventoryFacade inventoryFacade(ReleaseStockUseCase releaseStockUseCase) {
    return new InventoryFacade(releaseStockUseCase);
  }
}

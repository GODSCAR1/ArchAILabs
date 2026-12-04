package com.codeja.master_acdc.inventory.infrastructure.adapters.out.persistence;

import com.codeja.master_acdc.inventory.domain.exception.StockBusyException;
import com.codeja.master_acdc.inventory.domain.exception.StockRecordNotFoundException;
import com.codeja.master_acdc.inventory.domain.model.StockBalance;
import com.codeja.master_acdc.inventory.domain.port.StockRepository;
import com.codeja.master_acdc.inventory.domain.port.StockReservationRepository;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Collection;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Adaptador de persistencia de Inventario. Cada cambio real del saldo incrementa la versión e
 * inserta su evento en {@code inventory_stock_outbox} dentro de la misma transacción (ADR 0020).
 */
public final class StockRepositoryAdapter implements StockRepository, StockReservationRepository {

  private final StockJpaRepository stockJpaRepository;
  private final JdbcTemplate jdbc;

  public StockRepositoryAdapter(StockJpaRepository stockJpaRepository, JdbcTemplate jdbc) {
    this.stockJpaRepository = stockJpaRepository;
    this.jdbc = jdbc;
  }

  @Override
  public Set<UUID> findExistingProductIds(Collection<UUID> productIds) {
    if (productIds.isEmpty()) {
      return Set.of();
    }
    return stockJpaRepository.findProductIdsIn(productIds);
  }

  @Override
  public StockBalance findForUpdateById(UUID productId) {
    return toBalance(findForUpdate(productId));
  }

  @Override
  public void save(StockBalance balance) {
    Optional<StockJpaEntity> existing = stockJpaRepository.findForUpdateById(balance.productId());
    if (existing.isEmpty()) {
      stockJpaRepository.saveAndFlush(
          new StockJpaEntity(balance.productId(), balance.available(), 1));
      record(balance.productId(), balance.available(), 1);
      return;
    }
    StockJpaEntity entity = existing.get();
    if (entity.available() == balance.available()) {
      return;
    }
    long nextVersion = entity.stockVersion() + 1;
    entity.update(balance.available(), nextVersion);
    stockJpaRepository.saveAndFlush(entity);
    record(balance.productId(), balance.available(), nextVersion);
  }

  @Override
  public boolean discountIfAvailable(UUID productId, int quantity) {
    Optional<StockJpaEntity> existing = stockJpaRepository.findForUpdateById(productId);
    if (existing.isEmpty() || existing.get().available() < quantity) {
      return false;
    }
    StockJpaEntity entity = existing.get();
    int nextAvailable = entity.available() - quantity;
    long nextVersion = entity.stockVersion() + 1;
    entity.update(nextAvailable, nextVersion);
    stockJpaRepository.saveAndFlush(entity);
    record(productId, nextAvailable, nextVersion);
    return true;
  }

  @Override
  public void release(UUID productId, int quantity) {
    StockJpaEntity entity = findForUpdate(productId);
    int nextAvailable = entity.available() + quantity;
    long nextVersion = entity.stockVersion() + 1;
    entity.update(nextAvailable, nextVersion);
    stockJpaRepository.saveAndFlush(entity);
    record(productId, nextAvailable, nextVersion);
  }

  private StockJpaEntity findForUpdate(UUID productId) {
    try {
      return stockJpaRepository
          .findForUpdateById(productId)
          .orElseThrow(() -> new StockRecordNotFoundException(productId));
    } catch (PessimisticLockingFailureException exception) {
      throw new StockBusyException(productId, exception);
    }
  }

  private static StockBalance toBalance(StockJpaEntity entity) {
    return new StockBalance(entity.productId(), entity.available());
  }

  private void record(UUID productId, int available, long stockVersion) {
    UUID eventId = UUID.randomUUID();
    Instant occurredAt = Instant.now();
    String message =
        StockEventMessageMapper.toMessage(eventId, productId, available, stockVersion, occurredAt);
    jdbc.update(
        """
        insert into inventory_stock_outbox
        (product_id, stock_version, event_id, occurred_at, message)
        values (?, ?, ?, ?, cast(? as jsonb))
        """,
        productId,
        stockVersion,
        eventId,
        Timestamp.from(occurredAt),
        message);
  }
}

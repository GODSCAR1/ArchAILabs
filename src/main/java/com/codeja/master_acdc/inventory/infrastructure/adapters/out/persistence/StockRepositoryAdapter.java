package com.codeja.master_acdc.inventory.infrastructure.adapters.out.persistence;

import com.codeja.master_acdc.inventory.domain.exception.StockBusyException;
import com.codeja.master_acdc.inventory.domain.exception.StockRecordNotFoundException;
import com.codeja.master_acdc.inventory.domain.model.StockBalance;
import com.codeja.master_acdc.inventory.domain.port.CheckoutStock;
import com.codeja.master_acdc.inventory.domain.port.StockRepository;
import com.codeja.master_acdc.inventory.domain.port.StockReservationRepository;
import com.codeja.master_acdc.inventory.infrastructure.tracing.TraceContext;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Adaptador de persistencia de Inventario. Cada cambio real del saldo incrementa la versión e
 * inserta su evento en {@code inventory_stock_outbox} dentro de la misma transacción (ADR 0020).
 */
public final class StockRepositoryAdapter
    implements StockRepository, StockReservationRepository, CheckoutStock {

  private final StockJpaRepository stockJpaRepository;
  private final JdbcTemplate jdbc;
  private final TraceContext trace;

  public StockRepositoryAdapter(
      StockJpaRepository stockJpaRepository, JdbcTemplate jdbc, TraceContext trace) {
    this.stockJpaRepository = stockJpaRepository;
    this.jdbc = jdbc;
    this.trace = trace;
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

  @Override
  public Map<UUID, StockBalance> findForUpdate(Collection<UUID> productIds) {
    if (productIds.isEmpty()) {
      return Map.of();
    }
    Map<UUID, StockBalance> balances = new LinkedHashMap<>();
    for (StockJpaEntity entity : findAllForUpdate(productIds)) {
      balances.put(entity.productId(), toBalance(entity));
    }
    return balances;
  }

  @Override
  public void saveAll(Collection<StockBalance> balances) {
    if (balances.isEmpty()) {
      return;
    }
    List<StockBalance> ordered =
        balances.stream().sorted(java.util.Comparator.comparing(StockBalance::productId)).toList();
    Map<UUID, StockJpaEntity> entities = new LinkedHashMap<>();
    for (StockJpaEntity entity :
        findAllForUpdate(ordered.stream().map(StockBalance::productId).toList())) {
      entities.put(entity.productId(), entity);
    }
    List<PendingStockEvent> changed = new ArrayList<>();
    for (StockBalance balance : ordered) {
      StockJpaEntity entity = entities.get(balance.productId());
      if (entity == null) {
        throw new StockRecordNotFoundException(balance.productId());
      }
      if (entity.available() == balance.available()) {
        continue;
      }
      changed.add(
          new PendingStockEvent(
              balance.productId(), balance.available(), entity.stockVersion() + 1));
    }
    recordAll(changed);
  }

  private List<StockJpaEntity> findAllForUpdate(Collection<UUID> productIds) {
    return stockJpaRepository.findAllForUpdateByIdIn(productIds.stream().sorted().toList());
  }

  private void recordAll(List<PendingStockEvent> events) {
    if (events.isEmpty()) {
      return;
    }
    jdbc.batchUpdate(
        "update stock set available = ?, stock_version = ? where product_id = ?",
        events,
        100,
        (statement, event) -> {
          statement.setInt(1, event.available());
          statement.setLong(2, event.stockVersion());
          statement.setObject(3, event.productId());
        });
    jdbc.batchUpdate(
        """
        insert into inventory_stock_outbox
        (product_id, stock_version, event_id, occurred_at, message, traceparent)
        values (?, ?, ?, ?, cast(? as jsonb), ?)
        """,
        events,
        100,
        (statement, event) -> {
          UUID eventId = UUID.randomUUID();
          Instant occurredAt = Instant.now();
          statement.setObject(1, event.productId());
          statement.setLong(2, event.stockVersion());
          statement.setObject(3, eventId);
          statement.setTimestamp(4, Timestamp.from(occurredAt));
          statement.setString(
              5,
              StockEventMessageMapper.toMessage(
                  eventId, event.productId(), event.available(), event.stockVersion(), occurredAt));
          statement.setString(6, trace.capture());
        });
  }

  private record PendingStockEvent(UUID productId, int available, long stockVersion) {}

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
        (product_id, stock_version, event_id, occurred_at, message, traceparent)
        values (?, ?, ?, ?, cast(? as jsonb), ?)
        """,
        productId,
        stockVersion,
        eventId,
        Timestamp.from(occurredAt),
        message,
        trace.capture());
  }
}

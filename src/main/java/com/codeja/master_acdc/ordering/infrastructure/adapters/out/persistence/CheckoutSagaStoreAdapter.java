package com.codeja.master_acdc.ordering.infrastructure.adapters.out.persistence;

import com.codeja.master_acdc.ordering.domain.checkout.CheckoutSaga;
import com.codeja.master_acdc.ordering.domain.checkout.StoredCheckoutSaga;
import com.codeja.master_acdc.ordering.domain.port.CheckoutSagaStore;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.orm.ObjectOptimisticLockingFailureException;

/**
 * Persistencia JDBC del snapshot completo. El insert no sustituye una SAGA existente y la
 * actualización hace CAS por versión, preservando los datos inmutables.
 */
public final class CheckoutSagaStoreAdapter implements CheckoutSagaStore {
  private static final String COLUMNS =
      "id, order_id, lines::text as lines, total, currency, policy::text as policy, state,"
          + " deadline, retries, reason, compensation_step, payment_requested, version, created_at";

  private final JdbcTemplate jdbc;

  public CheckoutSagaStoreAdapter(JdbcTemplate jdbc) {
    this.jdbc = jdbc;
  }

  @Override
  public Optional<StoredCheckoutSaga> load(UUID sagaId) {
    return find("select " + COLUMNS + " from checkout_saga where id = ?", sagaId);
  }

  @Override
  public Optional<StoredCheckoutSaga> loadByOrderId(UUID orderId) {
    return find("select " + COLUMNS + " from checkout_saga where order_id = ?", orderId);
  }

  @Override
  public List<UUID> findOverdue(Instant now, int limit) {
    return jdbc.query(
        """
        select id
        from checkout_saga
        where deadline is not null and deadline <= ?
        order by deadline, id
        limit ?
        """,
        (row, index) -> row.getObject("id", UUID.class),
        Timestamp.from(now),
        limit);
  }

  @Override
  public Optional<StoredCheckoutSaga> loadOverdue(UUID sagaId, Instant now) {
    return findDue(
        "select "
            + COLUMNS
            + " from checkout_saga where id = ? and deadline is not null and deadline <= ?"
            + " for update skip locked",
        sagaId,
        Timestamp.from(now));
  }

  @Override
  public int save(CheckoutSaga saga, int expectedVersion) {
    CheckoutSagaRow row = CheckoutSagaPersistenceMapper.toRow(saga);
    if (expectedVersion == 0) {
      insert(row);
      return 1;
    }
    return update(row, expectedVersion);
  }

  private Optional<StoredCheckoutSaga> find(String sql, UUID identifier) {
    List<StoredCheckoutSaga> found =
        jdbc.query(sql, CheckoutSagaStoreAdapter::toStored, identifier);
    return found.stream().findFirst();
  }

  private Optional<StoredCheckoutSaga> findDue(String sql, UUID identifier, Timestamp deadline) {
    List<StoredCheckoutSaga> found =
        jdbc.query(sql, CheckoutSagaStoreAdapter::toStored, identifier, deadline);
    return found.stream().findFirst();
  }

  private void insert(CheckoutSagaRow row) {
    int inserted =
        jdbc.update(
            """
            insert into checkout_saga
            (id, order_id, lines, total, currency, policy, state, deadline, retries, reason,
             compensation_step, payment_requested, version)
            values (?, ?, cast(? as jsonb), ?, ?, cast(? as jsonb), ?, ?, ?, ?, ?, ?, 1)
            on conflict do nothing
            """,
            row.sagaId(),
            row.orderId(),
            row.lines(),
            row.total(),
            row.currency(),
            row.policy(),
            row.state(),
            timestamp(row.deadline()),
            row.retries(),
            row.reason(),
            row.step(),
            row.paymentRequested());
    if (inserted == 0) {
      throw conflict(row.sagaId());
    }
  }

  private int update(CheckoutSagaRow row, int expectedVersion) {
    int updated =
        jdbc.update(
            """
            update checkout_saga
            set state = ?, deadline = ?, retries = ?, reason = ?, compensation_step = ?,
                payment_requested = ?, version = version + 1, updated_at = now()
            where id = ? and version = ?
            """,
            row.state(),
            timestamp(row.deadline()),
            row.retries(),
            row.reason(),
            row.step(),
            row.paymentRequested(),
            row.sagaId(),
            expectedVersion);
    if (updated != 1) {
      throw conflict(row.sagaId());
    }
    return expectedVersion + 1;
  }

  private static StoredCheckoutSaga toStored(ResultSet row, int ignored) throws SQLException {
    @Nullable Timestamp deadline = row.getTimestamp("deadline");
    CheckoutSagaRow value =
        new CheckoutSagaRow(
            row.getObject("id", UUID.class),
            row.getObject("order_id", UUID.class),
            row.getString("lines"),
            row.getBigDecimal("total"),
            row.getString("currency"),
            row.getString("policy"),
            row.getString("state"),
            deadline == null ? null : deadline.toInstant(),
            row.getInt("retries"),
            row.getString("reason"),
            row.getString("compensation_step"),
            row.getBoolean("payment_requested"));
    return CheckoutSagaPersistenceMapper.toStored(
        value, row.getInt("version"), row.getTimestamp("created_at").toInstant());
  }

  private static @Nullable Timestamp timestamp(@Nullable Instant instant) {
    return instant == null ? null : Timestamp.from(instant);
  }

  private static ObjectOptimisticLockingFailureException conflict(UUID sagaId) {
    return new ObjectOptimisticLockingFailureException(CheckoutSaga.class, sagaId);
  }
}

package com.codeja.master_acdc.inventory.infrastructure.adapters.out.persistence;

import com.codeja.master_acdc.inventory.domain.model.StockReservation;
import com.codeja.master_acdc.inventory.domain.port.StockReservations;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Reservas durables de checkout. Serializa el acceso a una saga con un bloqueo asesor
 * transaccional, incluso cuando la fila aún no existe, con una espera acotada a dos segundos.
 */
public final class StockReservationRepositoryAdapter implements StockReservations {

  private final JdbcTemplate jdbc;

  public StockReservationRepositoryAdapter(JdbcTemplate jdbc) {
    this.jdbc = jdbc;
  }

  @Override
  public Optional<StockReservation> findForUpdate(UUID sagaId) {
    lockSaga(sagaId);
    List<StockReservation> found =
        jdbc.query(
            """
            select saga_id, order_id, state, lines::text as lines, reserve_result,
                   cancelled_before_creation
            from stock_reservation where saga_id = ?
            """,
            (row, index) ->
                StockReservationPersistenceMapper.toDomain(
                    new StockReservationPersistenceMapper.Row(
                        row.getObject("saga_id", UUID.class),
                        row.getObject("order_id", UUID.class),
                        row.getString("state"),
                        row.getString("lines"),
                        row.getString("reserve_result"),
                        row.getBoolean("cancelled_before_creation"))),
            sagaId);
    return found.stream().findFirst();
  }

  @Override
  public void save(StockReservation reservation) {
    jdbc.update(
        """
        insert into stock_reservation
        (saga_id, order_id, state, lines, reserve_result, cancelled_before_creation)
        values (?, ?, ?, cast(? as jsonb), ?, ?)
        on conflict (saga_id) do update set
          order_id = excluded.order_id,
          state = excluded.state,
          lines = excluded.lines,
          reserve_result = excluded.reserve_result,
          cancelled_before_creation = excluded.cancelled_before_creation
        """,
        reservation.sagaId(),
        reservation.orderId(),
        reservation.state().name(),
        StockReservationPersistenceMapper.linesJson(reservation),
        reservation.reserveResult().map(Enum::name).orElse(null),
        reservation.cancelledBeforeCreation());
  }

  private void lockSaga(UUID sagaId) {
    jdbc.execute("set local lock_timeout = '2s'");
    try {
      jdbc.execute(
          (ConnectionCallback<Void>)
              connection -> {
                try (PreparedStatement statement =
                    connection.prepareStatement(
                        "select pg_advisory_xact_lock(hashtextextended(?, 0))")) {
                  statement.setString(1, sagaId.toString());
                  statement.execute();
                }
                return null;
              });
    } catch (DataAccessException failure) {
      if (hasLockTimeout(failure)) {
        throw new CannotAcquireLockException("saga is busy: " + sagaId, failure);
      }
      throw failure;
    }
  }

  private static boolean hasLockTimeout(Throwable failure) {
    Throwable cause = failure;
    while (cause != null) {
      if (cause instanceof SQLException sql && "55P03".equals(sql.getSQLState())) {
        return true;
      }
      cause = cause.getCause();
    }
    return false;
  }
}

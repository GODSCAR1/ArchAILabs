package com.codeja.master_acdc.billing.infrastructure.adapters.out.persistence;

import com.codeja.master_acdc.billing.domain.model.Invoice;
import com.codeja.master_acdc.billing.domain.port.Invoices;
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
 * Facturas simuladas durables. Serializa el acceso a una compra con un bloqueo asesor transaccional
 * de Facturación, incluso cuando la fila aún no existe, con espera acotada a dos segundos. El
 * UNIQUE es defensa adicional: una escritura repetida no sobrescribe otra factura.
 */
public final class InvoiceRepositoryAdapter implements Invoices {
  private static final String LOCK_NAMESPACE = "billing:";

  private final JdbcTemplate jdbc;

  public InvoiceRepositoryAdapter(JdbcTemplate jdbc) {
    this.jdbc = jdbc;
  }

  @Override
  public Optional<Invoice> findForUpdate(UUID sagaId) {
    lockSaga(sagaId);
    List<Invoice> found =
        jdbc.query(
            """
            select invoice_id, saga_id, order_id, total, currency, issued_at
            from billing_invoice where saga_id = ?
            """,
            (row, index) ->
                InvoicePersistenceMapper.toDomain(
                    new InvoicePersistenceMapper.Row(
                        row.getObject("invoice_id", UUID.class),
                        row.getObject("saga_id", UUID.class),
                        row.getObject("order_id", UUID.class),
                        row.getBigDecimal("total"),
                        row.getString("currency"),
                        row.getObject("issued_at", java.time.OffsetDateTime.class).toInstant())),
            sagaId);
    return found.stream().findFirst();
  }

  @Override
  public void save(Invoice invoice) {
    InvoicePersistenceMapper.Row row = InvoicePersistenceMapper.toRow(invoice);
    jdbc.update(
        """
        insert into billing_invoice (invoice_id, saga_id, order_id, total, currency, issued_at)
        values (?, ?, ?, ?, ?, ?)
        on conflict do nothing
        """,
        row.invoiceId(),
        row.sagaId(),
        row.orderId(),
        row.total(),
        row.currency(),
        java.sql.Timestamp.from(row.issuedAt()));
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
                  statement.setString(1, LOCK_NAMESPACE + sagaId);
                  statement.execute();
                }
                return null;
              });
    } catch (DataAccessException failure) {
      if (hasLockTimeout(failure)) {
        throw new CannotAcquireLockException("invoice saga is busy: " + sagaId, failure);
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

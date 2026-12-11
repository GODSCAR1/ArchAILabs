package com.codeja.master_acdc.payments.infrastructure.adapters.out.persistence;

import com.codeja.master_acdc.payments.domain.model.Payment;
import com.codeja.master_acdc.payments.domain.port.PaymentRepository;
import java.sql.Timestamp;
import java.time.Clock;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Persistencia del pago con serialización por sagas: inserta el candidato si falta y bloquea la
 * fila con un timeout acotado. Ambos comandos de una saga comparten esta sección crítica.
 */
public final class PaymentRepositoryAdapter implements PaymentRepository {
  private final JdbcTemplate jdbc;
  private final Clock clock;

  public PaymentRepositoryAdapter(JdbcTemplate jdbc, Clock clock) {
    this.jdbc = jdbc;
    this.clock = clock;
  }

  @Override
  public Payment saveWithLock(Payment candidate) {
    jdbc.execute(
        """
        SET LOCAL lock_timeout = '2s'
        """);
    Timestamp now = Timestamp.from(clock.instant());
    jdbc.update(
        """
        INSERT INTO payments.checkout_payment
          (id, order_id, total, currency, status, reason, charged, cancelled_before_capture,
           created_at, updated_at)
        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
        ON CONFLICT (id) DO NOTHING
        """,
        candidate.id(),
        candidate.orderId(),
        candidate.total().orElse(null),
        candidate.currency().orElse(null),
        candidate.status().name(),
        candidate.unavailableReason().map(Enum::name).orElse(null),
        candidate.charged(),
        candidate.cancelledBeforeCapture(),
        now,
        now);
    Optional<Payment> locked =
        Optional.ofNullable(
            jdbc.queryForObject(
                """
                SELECT id, order_id, total, currency, status, reason, charged,
                       cancelled_before_capture
                FROM payments.checkout_payment
                WHERE id = ?
                FOR UPDATE
                """,
                (row, index) -> PaymentPersistenceMapper.toDomain(row),
                candidate.id()));
    return locked.orElseThrow(
        () -> new IllegalStateException("Payment not found after insert: " + candidate.id()));
  }

  @Override
  public void save(Payment payment) {
    jdbc.update(
        """
        UPDATE payments.checkout_payment
        SET total = ?, currency = ?, status = ?, reason = ?, charged = ?,
            cancelled_before_capture = ?, updated_at = ?
        WHERE id = ?
        """,
        payment.total().orElse(null),
        payment.currency().orElse(null),
        payment.status().name(),
        payment.unavailableReason().map(Enum::name).orElse(null),
        payment.charged(),
        payment.cancelledBeforeCapture(),
        Timestamp.from(clock.instant()),
        payment.id());
  }
}

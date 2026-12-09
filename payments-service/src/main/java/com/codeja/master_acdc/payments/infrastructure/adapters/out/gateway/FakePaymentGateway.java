package com.codeja.master_acdc.payments.infrastructure.adapters.out.gateway;

import com.codeja.master_acdc.payments.domain.model.CaptureOutcome;
import com.codeja.master_acdc.payments.domain.port.PaymentGateway;
import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Pasarela simulada local y durable: la selección por importe vive en {@link
 * FakePaymentGatewayBehavior} y cada movimiento se guarda en la transacción del comando.
 */
public final class FakePaymentGateway implements PaymentGateway {
  private final JdbcTemplate jdbc;
  private final FakePaymentGatewayBehavior behavior;
  private final Clock clock;

  public FakePaymentGateway(JdbcTemplate jdbc, FakePaymentGatewayBehavior behavior, Clock clock) {
    this.jdbc = jdbc;
    this.behavior = behavior;
    this.clock = clock;
  }

  @Override
  public CaptureOutcome capture(UUID sagaId, BigDecimal total, String currency) {
    CaptureOutcome outcome = behavior.outcome(total);
    if (outcome == CaptureOutcome.APPROVED || outcome == CaptureOutcome.CAPTURED_NO_RESPONSE) {
      record(sagaId, "CAPTURE", "capture-" + sagaId, total, currency);
    }
    return outcome;
  }

  @Override
  public void refund(UUID sagaId, BigDecimal total, String currency) {
    record(sagaId, "REFUND", "refund-" + sagaId, total, currency);
  }

  private void record(
      UUID sagaId, String operation, String key, BigDecimal amount, String currency) {
    int inserted =
        jdbc.update(
            """
            INSERT INTO payments.fake_gateway_operation
              (id, payment_id, idempotency_key, operation, amount, currency, occurred_at)
            VALUES (?, ?, ?, ?, ?, ?, ?)
            ON CONFLICT (idempotency_key) DO NOTHING
            """,
            UUID.randomUUID(),
            sagaId,
            key,
            operation,
            amount,
            currency,
            Timestamp.from(clock.instant()));
    if (inserted == 0) {
      validateExisting(key, sagaId, operation, amount, currency);
    }
  }

  private void validateExisting(
      String key, UUID sagaId, String operation, BigDecimal amount, String currency) {
    Operation existing =
        Optional.ofNullable(
                jdbc.queryForObject(
                    """
                    SELECT payment_id, operation, amount, currency
                    FROM payments.fake_gateway_operation
                    WHERE idempotency_key = ?
                    """,
                    (row, index) -> map(row),
                    key))
            .orElseThrow(
                () -> new IllegalStateException("Fake gateway operation not found: " + key));
    if (!existing.paymentId().equals(sagaId)
        || !existing.operation().equals(operation)
        || existing.amount().compareTo(amount) != 0
        || !existing.currency().equals(currency)) {
      throw new IllegalStateException("Fake gateway operation does not match " + key);
    }
  }

  private static Operation map(ResultSet row) throws SQLException {
    return new Operation(
        row.getObject("payment_id", UUID.class),
        row.getString("operation"),
        row.getBigDecimal("amount"),
        row.getString("currency"));
  }

  private record Operation(UUID paymentId, String operation, BigDecimal amount, String currency) {}
}

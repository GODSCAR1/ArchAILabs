package com.codeja.master_acdc.payments.infrastructure.adapters.out.persistence;

import com.codeja.master_acdc.payments.domain.model.Payment;
import com.codeja.master_acdc.payments.domain.model.PaymentSnapshot;
import com.codeja.master_acdc.payments.domain.model.PaymentStatus;
import com.codeja.master_acdc.payments.domain.model.PaymentUnavailableReason;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/** Traduce la fila de {@code payments.checkout_payment} al agregado; solo persistencia restaura. */
final class PaymentPersistenceMapper {
  private PaymentPersistenceMapper() {}

  static Payment toDomain(ResultSet row) throws SQLException {
    return Payment.restore(
        new PaymentSnapshot(
            row.getObject("id", UUID.class),
            row.getObject("order_id", UUID.class),
            row.getBigDecimal("total"),
            row.getString("currency"),
            PaymentStatus.valueOf(row.getString("status")),
            reason(row.getString("reason")),
            row.getBoolean("cancelled_before_capture"),
            row.getBoolean("charged")));
  }

  private static @Nullable PaymentUnavailableReason reason(@Nullable String value) {
    return value == null ? null : PaymentUnavailableReason.valueOf(value);
  }
}

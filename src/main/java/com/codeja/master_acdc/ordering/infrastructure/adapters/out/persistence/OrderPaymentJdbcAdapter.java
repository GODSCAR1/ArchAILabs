package com.codeja.master_acdc.ordering.infrastructure.adapters.out.persistence;

import com.codeja.master_acdc.ordering.domain.exception.OrderNotConfirmableException;
import com.codeja.master_acdc.ordering.domain.model.Order;
import com.codeja.master_acdc.ordering.domain.model.PaymentAttempt;
import com.codeja.master_acdc.ordering.domain.port.OrderPayments;
import java.math.BigDecimal;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;

public final class OrderPaymentJdbcAdapter implements OrderPayments {
  private final JdbcTemplate jdbc;

  public OrderPaymentJdbcAdapter(JdbcTemplate jdbc) {
    this.jdbc = jdbc;
  }

  @Override
  public Optional<BigDecimal> fixedAmount(UUID orderId, UUID customerId) {
    return jdbc.query(
        """
        select payment_amount from orders where id = ? and customer_id = ?
        """,
        rs -> rs.next() ? Optional.ofNullable(rs.getBigDecimal(1)) : Optional.empty(),
        orderId,
        customerId);
  }

  @Override
  public PaymentAttempt startAttempt(Order order, BigDecimal amount) {
    int updated =
        jdbc.update(
            """
            update orders set status = ?, version = ?, payment_amount = coalesce(payment_amount, ?)
            where id = ? and customer_id = ? and status = 'PENDING' and version = ?
            """,
            order.status().name(),
            order.version(),
            amount,
            order.id(),
            order.customerId(),
            order.version() - 1);
    if (updated == 0) {
      throw new OrderNotConfirmableException(order.id());
    }
    return jdbc.query(
            """
            select payment_amount, payment_attempt from orders where id = ? and customer_id = ?
            """,
            rs ->
                rs.next()
                    ? Optional.of(new PaymentAttempt(rs.getBigDecimal(1), rs.getInt(2)))
                    : Optional.<PaymentAttempt>empty(),
            order.id(),
            order.customerId())
        .orElseThrow(() -> new OrderNotConfirmableException(order.id()));
  }

  @Override
  public void abandonAttempt(Order order, boolean declined) {
    int updated =
        jdbc.update(
            """
             update orders set status = ?, version = ?, payment_attempt = payment_attempt + ?
             where id = ? and customer_id = ? and status = 'PAYING' and version = ?
            """,
            order.status().name(),
            order.version(),
            declined ? 1 : 0,
            order.id(),
            order.customerId(),
            order.version() - 1);
    if (updated != 1) {
      throw new OrderNotConfirmableException(order.id());
    }
  }

  @Override
  public void settle(Order order) {
    int updated =
        jdbc.update(
            """
             update orders set status = ?, version = ?
             where id = ? and customer_id = ? and status = 'PAYING' and version = ?
            """,
            order.status().name(),
            order.version(),
            order.id(),
            order.customerId(),
            order.version() - 1);
    if (updated != 1) {
      throw new OrderNotConfirmableException(order.id());
    }
  }
}

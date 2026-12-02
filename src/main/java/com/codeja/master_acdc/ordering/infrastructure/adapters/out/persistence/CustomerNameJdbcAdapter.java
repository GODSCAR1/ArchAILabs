package com.codeja.master_acdc.ordering.infrastructure.adapters.out.persistence;

import com.codeja.master_acdc.ordering.domain.port.FindCustomerName;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;

public final class CustomerNameJdbcAdapter implements FindCustomerName {
  private final JdbcTemplate jdbc;

  public CustomerNameJdbcAdapter(JdbcTemplate jdbc) {
    this.jdbc = jdbc;
  }

  @Override
  public Optional<String> findById(UUID customerId) {
    return jdbc.query(
        """
        select name from customers where id = ?
        """,
        rs -> rs.next() ? Optional.ofNullable(rs.getString(1)) : Optional.empty(),
        customerId);
  }
}

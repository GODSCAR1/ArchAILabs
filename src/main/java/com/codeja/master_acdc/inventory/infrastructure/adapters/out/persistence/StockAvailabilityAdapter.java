package com.codeja.master_acdc.inventory.infrastructure.adapters.out.persistence;

import com.codeja.master_acdc.inventory.domain.port.StockAvailability;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;

public final class StockAvailabilityAdapter implements StockAvailability {
  private final NamedParameterJdbcTemplate jdbc;

  public StockAvailabilityAdapter(NamedParameterJdbcTemplate jdbc) {
    this.jdbc = jdbc;
  }

  @Override
  public Map<UUID, Integer> findByProductIds(List<UUID> ids) {
    if (ids.isEmpty()) {
      return Map.of();
    }
    return jdbc.query(
        """
        select product_id, available from stock where product_id in (:ids)
        """,
        Map.of("ids", ids),
        rows -> {
          Map<UUID, Integer> availability = new HashMap<>();
          while (rows.next()) {
            availability.put(rows.getObject("product_id", UUID.class), rows.getInt("available"));
          }
          return availability;
        });
  }
}

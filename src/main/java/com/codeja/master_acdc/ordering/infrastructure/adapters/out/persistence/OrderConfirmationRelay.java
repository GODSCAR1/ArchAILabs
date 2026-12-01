package com.codeja.master_acdc.ordering.infrastructure.adapters.out.persistence;

import com.codeja.master_acdc.inventory.api.StockProjection;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

/** Procesa como máximo un evento sin mantener una transacción durante la publicación. */
public final class OrderConfirmationRelay {
  private final JdbcTemplate jdbc;
  private final StockProjection projection;
  private final TransactionTemplate transactions;

  public OrderConfirmationRelay(
      JdbcTemplate jdbc, StockProjection projection, TransactionTemplate transactions) {
    this.jdbc = jdbc;
    this.projection = projection;
    this.transactions = transactions;
  }

  public void processOne() {
    var events =
        transactions.execute(
            status ->
                jdbc.query(
                    """
                    select id, product_ids from order_confirmation_outbox
                    where processed_at is null order by created_at, id
                    limit 1
                    """,
                    (row, index) ->
                        new Event(
                            row.getObject("id", UUID.class),
                            Arrays.asList((UUID[]) row.getArray("product_ids").getArray()))));
    if (events.isEmpty()) {
      return;
    }
    Event event = events.getFirst();
    projection.publish(event.productIds());
    transactions.executeWithoutResult(
        status ->
            jdbc.update(
                """
                update order_confirmation_outbox set processed_at = current_timestamp
                where id = ? and processed_at is null
                """,
                event.id()));
  }

  private record Event(UUID id, List<UUID> productIds) {}
}

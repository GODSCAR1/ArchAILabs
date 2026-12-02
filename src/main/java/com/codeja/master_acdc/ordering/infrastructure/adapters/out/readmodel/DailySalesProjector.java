package com.codeja.master_acdc.ordering.infrastructure.adapters.out.readmodel;

import static org.springframework.data.mongodb.core.query.Criteria.where;
import static org.springframework.data.mongodb.core.query.Query.query;

import com.codeja.master_acdc.ordering.application.OrderProjectionRejectedException;
import com.codeja.master_acdc.ordering.application.port.OrderProjectionEvent;
import com.codeja.master_acdc.ordering.application.port.ProjectDailySales;
import java.math.BigDecimal;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.aggregation.Aggregation;

public final class DailySalesProjector implements ProjectDailySales {
  static final String MISSING_CONFIRMED_AMOUNT = "missing-confirmed-amount";
  static final String INVALID_CONFIRMED_AMOUNT = "invalid-confirmed-amount";
  private static final String CONFIRMED = "order.confirmed.v1";

  private final MongoTemplate mongo;
  private final String contributions;
  private final String days;

  public DailySalesProjector(MongoTemplate mongo, String contributions, String days) {
    this.mongo = mongo;
    this.contributions = contributions;
    this.days = days;
  }

  @Override
  public void project(OrderProjectionEvent event) {
    if (!CONFIRMED.equals(event.header().type())) {
      return;
    }
    BigDecimal fixedAmount = amount(event);
    String saleDay = DailySalesMongoMapper.saleDay(event);
    mongo.upsert(
        query(where("_id").is(event.header().orderId())),
        DailySalesMongoMapper.contribution(event, fixedAmount),
        DailySalesContributionDocument.class,
        contributions);
    var total = total(saleDay);
    if (total == null) {
      throw new IllegalStateException("daily sales aggregation returned no row");
    }
    mongo.upsert(
        query(where("_id").is(saleDay)),
        DailySalesMongoMapper.day(total),
        DailySalesDocument.class,
        days);
  }

  private DailySalesTotal total(String saleDay) {
    return mongo
        .aggregate(
            Aggregation.newAggregation(
                Aggregation.match(where("saleDay").is(saleDay)),
                Aggregation.group("saleDay")
                    .count()
                    .as("paidOrderCount")
                    .sum("fixedAmount")
                    .as("totalAmount")),
            contributions,
            DailySalesTotal.class)
        .getUniqueMappedResult();
  }

  private static BigDecimal amount(OrderProjectionEvent event) {
    var raw =
        event
            .fixedAmount()
            .orElseThrow(() -> new OrderProjectionRejectedException(MISSING_CONFIRMED_AMOUNT));
    try {
      var amount = new BigDecimal(raw);
      if (amount.signum() < 0
          || amount.stripTrailingZeros().scale() > 2
          || amount.precision() - amount.scale() > 17) {
        throw new OrderProjectionRejectedException(INVALID_CONFIRMED_AMOUNT);
      }
      return amount;
    } catch (NumberFormatException invalid) {
      throw new OrderProjectionRejectedException(INVALID_CONFIRMED_AMOUNT, invalid);
    }
  }
}

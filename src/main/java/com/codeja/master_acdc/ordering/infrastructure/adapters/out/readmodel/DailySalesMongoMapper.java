package com.codeja.master_acdc.ordering.infrastructure.adapters.out.readmodel;

import com.codeja.master_acdc.ordering.application.port.OrderProjectionEvent;
import java.math.BigDecimal;
import java.time.ZoneOffset;
import java.util.Date;
import org.springframework.data.mongodb.core.query.Update;

final class DailySalesMongoMapper {
  private DailySalesMongoMapper() {}

  static String saleDay(OrderProjectionEvent event) {
    return event.header().occurredAt().atZone(ZoneOffset.UTC).toLocalDate().toString();
  }

  static Update contribution(OrderProjectionEvent event, BigDecimal fixedAmount) {
    return new Update()
        .setOnInsert("paymentVersion", event.header().aggregateVersion())
        .setOnInsert("occurredAt", Date.from(event.header().occurredAt()))
        .setOnInsert("saleDay", saleDay(event))
        .setOnInsert("fixedAmount", fixedAmount);
  }

  static Update day(DailySalesTotal total) {
    return new Update()
        .set("paidOrderCount", total.paidOrderCount())
        .set("totalAmount", total.totalAmount());
  }
}

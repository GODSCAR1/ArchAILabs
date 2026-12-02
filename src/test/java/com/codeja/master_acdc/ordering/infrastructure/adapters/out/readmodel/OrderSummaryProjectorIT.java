package com.codeja.master_acdc.ordering.infrastructure.adapters.out.readmodel;

import com.codeja.master_acdc.ordering.application.port.OrderProjectionEvent;
import com.codeja.master_acdc.ordering.application.port.ProjectOrderSummary;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;

class OrderSummaryProjectorIT extends OrderProjectorSupport {
  @Autowired private ObjectProvider<ProjectOrderSummary> projector;

  @Override
  void project(OrderProjectionEvent event) {
    projector.getObject().project(event);
  }

  @Override
  String collection() {
    return "order_summaries";
  }
}

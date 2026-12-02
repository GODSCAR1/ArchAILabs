package com.codeja.master_acdc.ordering.infrastructure.adapters.out.readmodel;

import com.codeja.master_acdc.ordering.application.port.OrderProjectionEvent;
import com.codeja.master_acdc.ordering.application.port.ProjectOrderDetail;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;

class OrderDetailProjectorIT extends OrderProjectorSupport {
  @Autowired private ObjectProvider<ProjectOrderDetail> projector;

  @Override
  void project(OrderProjectionEvent event) {
    projector.getObject().project(event);
  }

  @Override
  String collection() {
    return "order_details";
  }
}

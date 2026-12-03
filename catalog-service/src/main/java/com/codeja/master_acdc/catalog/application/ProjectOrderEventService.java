package com.codeja.master_acdc.catalog.application;

import com.codeja.master_acdc.catalog.application.port.ProjectOrderEvent;
import com.codeja.master_acdc.catalog.domain.model.ProjectOrderEventCommand;
import com.codeja.master_acdc.catalog.domain.model.ProjectOrderEventCommand.Line;
import com.codeja.master_acdc.catalog.domain.port.ProductSalesView;
import java.util.function.Consumer;

public final class ProjectOrderEventService implements ProjectOrderEvent {
  private final ProductSalesView view;

  public ProjectOrderEventService(ProductSalesView view) {
    this.view = view;
  }

  @Override
  public void project(ProjectOrderEventCommand command) {
    Consumer<Line> effect =
        switch (command.action()) {
          case RESERVE ->
              line ->
                  view.recordReservation(
                      line.productId(), line.quantity(), command.eventId(), command.occurredAt());
          case SELL ->
              line ->
                  view.recordSale(
                      line.productId(), line.quantity(), command.eventId(), command.occurredAt());
          case RELEASE ->
              line ->
                  view.releaseReservation(
                      line.productId(), line.quantity(), command.eventId(), command.occurredAt());
          case REVERT ->
              line ->
                  view.revertSale(
                      line.productId(), line.quantity(), command.eventId(), command.occurredAt());
        };
    command.lines().forEach(effect);
  }
}

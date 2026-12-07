package com.codeja.master_acdc.ordering.infrastructure.adapters.out.readmodel;

import com.codeja.master_acdc.ordering.application.port.OrderSupportProjectionEvent;
import java.util.Date;
import org.bson.Document;

/** Subdocumentos deterministas: la reentrega conserva exactamente el contenido del conjunto. */
final class OrderSupportMongoMapper {
  private OrderSupportMongoMapper() {}

  static Document history(OrderSupportProjectionEvent event) {
    var header = event.header();
    var history =
        new Document("eventId", header.eventId())
            .append("type", header.type())
            .append("occurredAt", Date.from(header.occurredAt()))
            .append("aggregateVersion", header.aggregateVersion());
    event.checkout().ifPresent(progress -> history.append("checkout", checkout(progress)));
    event.rejection().ifPresent(rejection -> history.append("rejection", rejection(rejection)));
    return history;
  }

  static Document checkout(OrderSupportProjectionEvent.Progress progress) {
    var snapshot = progress.snapshot();
    var document =
        new Document("sagaId", progress.sagaId())
            .append("sagaVersion", progress.sagaVersion())
            .append("stepIndex", progress.stepIndex())
            .append("step", progress.step())
            .append("state", snapshot.state())
            .append("retries", snapshot.retries());
    snapshot.reason().ifPresent(reason -> document.append("reason", reason));
    snapshot.compensationStep().ifPresent(step -> document.append("compensationStep", step));
    snapshot.deadline().ifPresent(deadline -> document.append("deadline", Date.from(deadline)));
    return document;
  }

  static Document rejection(OrderSupportProjectionEvent.Rejection rejection) {
    return new Document("sagaId", rejection.sagaId()).append("reason", rejection.reason());
  }
}

package com.codeja.master_acdc.catalog.infrastructure.adapters.out.mongo;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.bson.Document;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;

class ProductSalesViewMongoAdapterTest {
  private static final UUID PRODUCT_ID = UUID.randomUUID();
  private static final UUID EVENT_ID = UUID.randomUUID();
  private static final Instant OCCURRED_AT = Instant.parse("2026-12-03T10:15:30Z");

  private final MongoTemplate mongo = mock(MongoTemplate.class);
  private final ProductSalesViewMongoAdapter adapter = new ProductSalesViewMongoAdapter(mongo);

  @Test
  @DisplayName("La reserva incrementa las unidades reservadas")
  void should_increment_reserved_when_recording_reservation() {
    adapter.recordReservation(PRODUCT_ID, 3, EVENT_ID, OCCURRED_AT);

    assertThat(capturedEffect())
        .containsEntry("$inc", new Document("unitsSold", 0L).append("reserved", 3L));
    assertThat(capturedEffect())
        .containsEntry("$max", new Document("lastOrderAt", OCCURRED_AT))
        .containsEntry("$addToSet", new Document("appliedEvents", EVENT_ID));
  }

  @Test
  @DisplayName("La venta convierte la reserva en unidades vendidas")
  void should_move_reserved_to_sold_when_recording_sale() {
    adapter.recordSale(PRODUCT_ID, 2, EVENT_ID, OCCURRED_AT);

    assertThat(capturedEffect())
        .containsEntry("$inc", new Document("unitsSold", 2L).append("reserved", -2L));
  }

  @Test
  @DisplayName("La liberación decrementa solo las unidades reservadas")
  void should_decrement_reserved_when_releasing_reservation() {
    adapter.releaseReservation(PRODUCT_ID, 4, EVENT_ID, OCCURRED_AT);

    assertThat(capturedEffect())
        .containsEntry("$inc", new Document("unitsSold", 0L).append("reserved", -4L));
  }

  @Test
  @DisplayName("La reversión decrementa solo las unidades vendidas")
  void should_decrement_sold_when_reverting_sale() {
    adapter.revertSale(PRODUCT_ID, 5, EVENT_ID, OCCURRED_AT);

    assertThat(capturedEffect())
        .containsEntry("$inc", new Document("unitsSold", -5L).append("reserved", 0L));
  }

  @Test
  @DisplayName("El efecto solo se aplica si el evento no está registrado")
  void should_skip_effect_when_event_is_already_applied() {
    adapter.recordSale(PRODUCT_ID, 2, EVENT_ID, OCCURRED_AT);

    Document filter = capturedEffectFilter();
    assertThat(filter).containsEntry("_id", PRODUCT_ID);
    assertThat(filter).containsEntry("appliedEvents", new Document("$ne", EVENT_ID));
  }

  @Test
  @DisplayName("La creación inserta los contadores a cero sin sobrescribir")
  void should_create_document_with_zero_counters_when_it_does_not_exist() {
    adapter.recordReservation(PRODUCT_ID, 1, EVENT_ID, OCCURRED_AT);

    Document creation = capturedCreationUpdate();
    assertThat(creation)
        .containsEntry(
            "$setOnInsert",
            new Document("unitsSold", 0L)
                .append("reserved", 0L)
                .append("lastOrderAt", OCCURRED_AT)
                .append("appliedEvents", List.of()));
  }

  @Test
  @DisplayName("La creación concurrente se trata como documento existente")
  void should_apply_effect_when_concurrent_creation_wins() {
    when(mongo.upsert(any(Query.class), any(Update.class), eq(ProductSalesDocument.class)))
        .thenThrow(new DuplicateKeyException("concurrent creation"));

    adapter.recordSale(PRODUCT_ID, 2, EVENT_ID, OCCURRED_AT);

    verify(mongo).updateFirst(any(Query.class), any(Update.class), eq(ProductSalesDocument.class));
  }

  private Document capturedEffect() {
    ArgumentCaptor<Update> update = ArgumentCaptor.forClass(Update.class);
    verify(mongo).updateFirst(any(Query.class), update.capture(), eq(ProductSalesDocument.class));
    return update.getValue().getUpdateObject();
  }

  private Document capturedEffectFilter() {
    ArgumentCaptor<Query> query = ArgumentCaptor.forClass(Query.class);
    verify(mongo).updateFirst(query.capture(), any(Update.class), eq(ProductSalesDocument.class));
    return query.getValue().getQueryObject();
  }

  private Document capturedCreationUpdate() {
    ArgumentCaptor<Update> update = ArgumentCaptor.forClass(Update.class);
    verify(mongo).upsert(any(Query.class), update.capture(), eq(ProductSalesDocument.class));
    return update.getValue().getUpdateObject();
  }
}

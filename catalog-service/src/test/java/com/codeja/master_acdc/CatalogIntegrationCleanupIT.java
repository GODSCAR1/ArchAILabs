package com.codeja.master_acdc;

import static org.assertj.core.api.Assertions.assertThat;

import org.bson.Document;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.mongodb.core.MongoTemplate;

@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class CatalogIntegrationCleanupIT extends IntegrationTest {
  @Autowired private MongoTemplate mongo;

  @Test
  @Order(1)
  void should_write_mongo_when_test_starts_clean() {
    mongo.getCollection("integration_cleanup").insertOne(new Document("value", "present"));
    assertThat(mongo.getCollection("integration_cleanup").countDocuments()).isEqualTo(1);
  }

  @Test
  @Order(2)
  void should_clean_mongo_when_next_test_starts() {
    assertThat(mongo.getCollection("integration_cleanup").countDocuments()).isZero();
  }
}

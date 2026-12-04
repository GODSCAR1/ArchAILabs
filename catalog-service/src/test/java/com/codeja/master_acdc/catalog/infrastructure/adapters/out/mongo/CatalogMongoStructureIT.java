package com.codeja.master_acdc.catalog.infrastructure.adapters.out.mongo;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.codeja.master_acdc.IntegrationTest;
import com.mongodb.MongoWriteException;
import com.mongodb.client.MongoClient;
import java.util.Date;
import java.util.List;
import java.util.UUID;
import org.bson.BsonBinary;
import org.bson.Document;
import org.bson.types.Decimal128;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.mongodb.core.MongoTemplate;

class CatalogMongoStructureIT extends IntegrationTest {

  @Autowired private MongoClient client;
  private MongoTemplate template;

  @BeforeEach
  void reset_database() {
    template = new MongoTemplate(client, "catalog_structure_test");
    template.getDb().drop();
  }

  @AfterEach
  void drop_isolated_database() {
    template.getDb().drop();
  }

  @Test
  @DisplayName("Arranque con estructura válida")
  void should_create_validator_and_required_indexes_when_initialized() {
    new CatalogSchemaValidator(template).initialize();
    new CatalogIndexInitializer(template).initialize();

    Document collection =
        template.getDb().listCollections().filter(new Document("name", "catalog_products")).first();
    assertThat(collection).isNotNull();
    Document validator =
        collection.getEmbedded(List.of("options", "validator", "$jsonSchema"), Document.class);
    assertThat(validator.getList("required", String.class))
        .contains("sku", "name", "price", "status", "category", "variants", "attributes");
    assertThat(template.getCollection("catalog_products").listIndexes())
        .extracting(index -> index.getString("name"))
        .contains("sku_unique", "category_price");
  }

  @Test
  @DisplayName("Documento inválido rechazado")
  void should_reject_document_without_price_when_schema_validator_is_active() {
    new CatalogSchemaValidator(template).initialize();
    new CatalogIndexInitializer(template).initialize();

    assertThatThrownBy(
            () ->
                template
                    .getCollection("catalog_products")
                    .insertOne(new Document("sku", "SKU-INVALID")))
        .isInstanceOf(MongoWriteException.class);
    assertThat(template.getCollection("catalog_products").countDocuments()).isZero();
  }

  // Lab S24 (ADR 0020): stockVersion es opcional (documentos anteriores a los eventos de stock) y,
  // si
  // está, es un entero no negativo.
  @Test
  @DisplayName("Versión de stock opcional y entera")
  void should_validate_stock_version_when_schema_validator_is_active() {
    new CatalogSchemaValidator(template).initialize();
    new CatalogIndexInitializer(template).initialize();
    var products = template.getCollection("catalog_products");

    products.insertOne(product("SKU-LEGACY"));
    products.insertOne(product("SKU-VERSIONED").append("stockVersion", 3L));

    assertThatThrownBy(
            () -> products.insertOne(product("SKU-NEGATIVE").append("stockVersion", -1L)))
        .isInstanceOf(MongoWriteException.class);
    assertThatThrownBy(() -> products.insertOne(product("SKU-DECIMAL").append("stockVersion", 1.5)))
        .isInstanceOf(MongoWriteException.class);
    assertThat(products.countDocuments()).isEqualTo(2);
  }

  private static Document product(String sku) {
    return new Document("sku", sku)
        .append("name", "Producto " + sku)
        .append("price", 100L)
        .append("status", "ACTIVE")
        .append("createdAt", new Date())
        .append("version", 0L)
        .append(
            "category",
            new Document("_id", new BsonBinary(UUID.randomUUID())).append("name", "Categoría"))
        .append("variants", List.of())
        .append("attributes", new Document())
        .append("availableStock", 5L)
        .append("rating", new Document("average", Decimal128.parse("0")).append("count", 0L))
        .append("latestReviews", List.of());
  }

  @Test
  @DisplayName("Índices reproducibles")
  void should_preserve_indexes_when_initializer_runs_repeatedly() {
    CatalogIndexInitializer initializer = new CatalogIndexInitializer(template);

    initializer.initialize();
    List<String> firstIndexes = indexNames();
    initializer.initialize();

    assertThat(indexNames()).containsExactlyElementsOf(firstIndexes);
    assertThat(firstIndexes).containsExactlyInAnyOrder("_id_", "sku_unique", "category_price");
  }

  private List<String> indexNames() {
    return template
        .getCollection("catalog_products")
        .listIndexes()
        .map(index -> index.getString("name"))
        .into(new java.util.ArrayList<>());
  }
}

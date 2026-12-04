package com.codeja.master_acdc.catalog.infrastructure.adapters.out.mongo;

import static org.assertj.core.api.Assertions.assertThat;

import com.codeja.master_acdc.IntegrationTest;
import com.codeja.master_acdc.catalog.application.port.ProductDetailUseCase;
import com.codeja.master_acdc.catalog.application.port.ProjectCatalogStockUseCase;
import com.codeja.master_acdc.catalog.domain.model.Category;
import com.codeja.master_acdc.catalog.domain.model.Price;
import com.codeja.master_acdc.catalog.domain.model.Product;
import com.codeja.master_acdc.catalog.domain.model.ProductDetail;
import com.codeja.master_acdc.catalog.domain.model.ProductName;
import com.codeja.master_acdc.catalog.domain.model.ProductRating;
import com.codeja.master_acdc.catalog.domain.model.ProductStatus;
import com.codeja.master_acdc.catalog.domain.model.Sku;
import com.codeja.master_acdc.catalog.domain.model.StockLevel;
import com.codeja.master_acdc.catalog.domain.port.ProductEditingRepository;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.cache.CacheManager;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.mapping.Document;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;

class CatalogStockProjectionIT extends IntegrationTest {
  @Autowired private MongoTemplate mongo;
  @Autowired private ProjectCatalogStockUseCase projectStock;
  @Autowired private ProductDetailUseCase productDetail;
  @Autowired private ProductEditingRepository editing;
  @Autowired private CacheManager cacheManager;

  @Test
  @DisplayName("Proyección de stock por evento")
  void should_project_available_and_version_when_event_is_newer() {
    ProductDetail product = insertProduct(5);

    projectStock.project(List.of(new StockLevel(product.id(), 3, 8)));

    assertThat(view(product.id()).availableStock()).isEqualTo(3);
    assertThat(view(product.id()).stockVersion()).isEqualTo(8);
  }

  @Test
  @DisplayName("Versión vieja no pisa una nueva")
  void should_keep_newer_projection_when_old_version_arrives() {
    ProductDetail product = insertProduct(5);
    projectStock.project(List.of(new StockLevel(product.id(), 3, 8)));

    projectStock.project(List.of(new StockLevel(product.id(), 9, 7)));

    assertThat(view(product.id()).availableStock()).isEqualTo(3);
    assertThat(view(product.id()).stockVersion()).isEqualTo(8);
  }

  @Test
  @DisplayName("Proyección repetida conserva la ficha cacheada")
  void should_keep_cached_detail_when_projection_is_repeated() {
    ProductDetail product = insertProduct(5);
    productDetail.findBySku(product.sku());
    var cache = cacheManager.getCache("products");
    assertThat(cache.get(product.sku())).isNotNull();

    projectStock.project(List.of(new StockLevel(product.id(), 5, 3)));
    projectStock.project(List.of(new StockLevel(product.id(), 5, 3)));

    assertThat(cache.get(product.sku())).isNotNull();
    assertThat(view(product.id()).stockVersion()).isEqualTo(3);
  }

  @Test
  @DisplayName("Dos consumidores compiten por el mismo producto")
  void should_keep_newest_available_and_version_when_two_consumers_compete() throws Exception {
    ProductDetail product = insertProduct(5);
    CatalogStockMongoAdapter adapter = new CatalogStockMongoAdapter(mongo);
    ExecutorService executor = Executors.newFixedThreadPool(2);
    try {
      CountDownLatch start = new CountDownLatch(1);
      Future<?> older =
          executor.submit(
              () -> {
                start.await();
                adapter.update(List.of(new StockLevel(product.id(), 5, 7)));
                return null;
              });
      Future<?> newer =
          executor.submit(
              () -> {
                start.await();
                adapter.update(List.of(new StockLevel(product.id(), 9, 8)));
                return null;
              });
      start.countDown();
      older.get(10, TimeUnit.SECONDS);
      newer.get(10, TimeUnit.SECONDS);
    } finally {
      executor.shutdownNow();
    }

    assertThat(view(product.id()).availableStock()).isEqualTo(9);
    assertThat(view(product.id()).stockVersion()).isEqualTo(8);
  }

  @Test
  @DisplayName("Proyección ignora productos desconocidos")
  void should_ignore_unknown_product_when_projection_arrives() {
    ProductDetail known = insertProduct(5);
    UUID unknown = UUID.randomUUID();

    projectStock.project(List.of(new StockLevel(known.id(), 4, 2), new StockLevel(unknown, 8, 2)));

    assertThat(view(known.id()).availableStock()).isEqualTo(4);
    assertThat(mongo.findById(unknown, CatalogProduct.class)).isNull();
  }

  @Test
  void should_preserve_stock_version_when_product_is_edited() {
    ProductDetail detail = insertProduct(5);
    projectStock.project(List.of(new StockLevel(detail.id(), 5, 3)));
    Product product =
        new Product(
            detail.id(),
            new ProductName("Nuevo nombre"),
            new Sku(detail.sku()),
            new Price(200),
            detail.category().id(),
            ProductStatus.ACTIVE,
            Instant.parse("2026-01-01T00:00:00Z"),
            0);

    editing.save(product);

    assertThat(view(detail.id()).availableStock()).isEqualTo(5);
    assertThat(view(detail.id()).stockVersion()).isEqualTo(3);
    assertThat(view(detail.id()).name()).isEqualTo("Nuevo nombre");
  }

  private ProductDetail insertProduct(int available) {
    ProductDetail detail = productDetail(available);
    mongo.insert(CatalogProductMongoMapper.toDocument(detail, Instant.now(), 0));
    return detail;
  }

  private CatalogStockView view(UUID productId) {
    List<CatalogStockView> rows =
        mongo.find(
            Query.query(Criteria.where("_id").is(productId)),
            CatalogStockView.class,
            "catalog_products");
    return rows.isEmpty() ? null : rows.getFirst();
  }

  private static ProductDetail productDetail(int available) {
    UUID productId = UUID.randomUUID();
    return new ProductDetail(
        productId,
        "SKU-" + productId,
        "Camisa",
        189900,
        ProductStatus.ACTIVE,
        new Category(UUID.randomUUID(), "Camisas"),
        available,
        List.of(),
        Map.of("material", "Lino"),
        new ProductRating(new BigDecimal("4.67").setScale(2), 1),
        List.of());
  }
}

@Document("catalog_products")
record CatalogStockView(
    @Id UUID id, String sku, String name, int availableStock, Long stockVersion) {}

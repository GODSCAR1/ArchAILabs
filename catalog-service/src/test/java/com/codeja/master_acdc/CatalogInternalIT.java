package com.codeja.master_acdc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.codeja.master_acdc.catalog.application.port.ProjectCatalogStockUseCase;
import com.codeja.master_acdc.catalog.domain.model.StockLevel;
import com.codeja.master_acdc.catalog.infrastructure.adapters.out.mongo.CatalogProduct;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.cache.CacheManager;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.ObjectMapper;

class CatalogInternalIT extends IntegrationTest {
  @Autowired private MockMvc mvc;
  @Autowired private ObjectMapper json;
  @Autowired private MongoTemplate mongo;
  @Autowired private CacheManager caches;
  @Autowired private ProjectCatalogStockUseCase projectStock;
  private UUID id;

  @BeforeEach
  void create_product() throws Exception {
    var response =
        mvc.perform(
                post("/api/products")
                    .header("Authorization", "Bearer " + TestTokens.issue("CATALOG_MANAGER"))
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{\"name\":\"Product\",\"price\":100,\"sku\":\"INTERNAL-1\"}"))
            .andExpect(status().isCreated())
            .andReturn();
    id =
        UUID.fromString(
            json.readTree(response.getResponse().getContentAsString()).get("id").asString());
  }

  @Test
  @DisplayName("Escritura anónima no modifica catálogo")
  void should_preserve_catalog_when_create_or_edit_has_no_jwt() throws Exception {
    mvc.perform(get("/api/products/INTERNAL-1")).andExpect(status().isOk());
    var cached = caches.getCache("products").get("INTERNAL-1").get();
    var products = mongo.findAll(CatalogProduct.class);
    mvc.perform(
            post("/api/products")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"Rejected\",\"sku\":\"REJECTED\",\"price\":100}"))
        .andExpect(status().isUnauthorized());
    mvc.perform(
            put("/api/products/{id}", id)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"Rejected\",\"price\":100,\"version\":0}"))
        .andExpect(status().isUnauthorized());
    assertThat(mongo.findAll(CatalogProduct.class)).containsExactlyElementsOf(products);
    assertThat(caches.getCache("products").get("INTERNAL-1").get()).isEqualTo(cached);
  }

  @Test
  @DisplayName("Edición autenticada conserva conflicto de versión")
  void should_preserve_product_when_real_bearer_edits_stale_version() throws Exception {
    String token = TestTokens.issue("CATALOG_MANAGER");
    var old = mongo.findById(id, CatalogProduct.class);
    mvc.perform(
            put("/api/products/{id}", id)
                .header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"Edited\",\"price\":200,\"version\":0}"))
        .andExpect(status().isOk());
    var productBefore = mongo.findById(id, CatalogProduct.class);
    assertEditedProduct(old, productBefore);
    var detail =
        mvc.perform(get("/api/products/INTERNAL-1")).andReturn().getResponse().getContentAsString();
    var cached = caches.getCache("products").get("INTERNAL-1").get();
    mvc.perform(
            put("/api/products/{id}", id)
                .header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"Edited\",\"price\":200,\"version\":0}"))
        .andExpect(status().isConflict())
        .andExpect(
            jsonPath("$.type")
                .value("https://api.master-acdc.dev/problems/concurrent-modification"));
    assertThat(caches.getCache("products").get("INTERNAL-1").get()).isEqualTo(cached);
    assertThat(mongo.findById(id, CatalogProduct.class)).isEqualTo(productBefore);
    assertThat(
            mvc.perform(get("/api/products/INTERNAL-1"))
                .andReturn()
                .getResponse()
                .getContentAsString())
        .isEqualTo(detail);
  }

  private static void assertEditedProduct(CatalogProduct old, CatalogProduct productBefore) {
    assertThat(productBefore)
        .isEqualTo(
            new CatalogProduct(
                old.id(),
                old.sku(),
                "Edited",
                200,
                old.status(),
                old.createdAt(),
                old.version() + 1,
                old.category(),
                old.variants(),
                old.attributes(),
                old.availableStock(),
                old.rating(),
                old.latestReviews()));
  }

  @Test
  @DisplayName("Lectura pública del catálogo")
  void should_return_not_found_when_public_category_routes_do_not_exist() throws Exception {
    var response =
        mvc.perform(get("/api/products/INTERNAL-1")).andExpect(status().isOk()).andReturn();
    assertThat(response.getRequest().getSession(false)).isNull();
    assertThat(response.getResponse().getCookie("JSESSIONID")).isNull();
    mvc.perform(get("/api/categories")).andExpect(status().isNotFound());
    mvc.perform(get("/api/categories/any")).andExpect(status().isNotFound());
    mvc.perform(post("/api/categories"))
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.type").value("https://api.master-acdc.dev/problems/unauthorized"));
  }

  @Test
  @DisplayName("Producto sin fila de stock")
  void should_show_zero_stock_when_product_has_not_received_projection() throws Exception {
    mvc.perform(get("/api/products/INTERNAL-1")).andExpect(jsonPath("$.stock").value(0));
  }

  @Test
  @DisplayName("Consulta parcial de precios")
  void should_return_only_existing_prices_when_ids_include_unknown_product() throws Exception {
    mvc.perform(
            get("/internal/catalog/prices")
                .param("ids", id.toString(), UUID.randomUUID().toString())
                .header("Authorization", "Bearer " + TestTokens.issue("CUSTOMER")))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.length()").value(1))
        .andExpect(jsonPath("$[0].id").value(id.toString()))
        .andExpect(jsonPath("$[0].sku").value("INTERNAL-1"))
        .andExpect(jsonPath("$[0].amount").value(100));
  }

  @Test
  @DisplayName("Consulta de precios sin autenticación")
  void should_reject_price_query_when_token_is_missing() throws Exception {
    mvc.perform(get("/internal/catalog/prices").param("ids", id.toString()))
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.type").value("https://api.master-acdc.dev/problems/unauthorized"));
  }

  // Lab S24 (ADR 0020): el stock llega por inventory.stock-levels. Los escenarios de proyección se
  // conservan con sus nombres y su estímulo pasa a ser el caso de uso que invoca el listener
  // (ProjectCatalogStockUseCase); el transporte Kafka lo cubren StockLevelEventsConsumerIT y
  // CatalogStockProjectionIT. La actualización es un findAndModify condicionado por la versión: no
  // cuenta como lectura (find, count, aggregate), así que los contadores solo miden recargas de
  // fichas.
  @Test
  @DisplayName("Proyección repetida conserva la ficha cacheada")
  void should_keep_cached_detail_when_stock_projection_is_repeated() throws Exception {
    projectStock.project(List.of(new StockLevel(id, 7, 1)));
    mvc.perform(get("/api/products/INTERNAL-1")).andExpect(jsonPath("$.stock").value(7));
    IntegrationTestBeans.resetReadCommands();
    projectStock.project(List.of(new StockLevel(id, 7, 1)));
    assertThat(IntegrationTestBeans.readCommands()).isZero();
    mvc.perform(get("/api/products/INTERNAL-1")).andExpect(jsonPath("$.stock").value(7));
    assertThat(IntegrationTestBeans.readCommands()).isZero();
  }

  @Test
  @DisplayName("Cambio de stock en la proyección")
  void should_invalidate_only_changed_sku_when_projection_updates_stock() throws Exception {
    var response =
        mvc.perform(
                post("/api/products")
                    .header("Authorization", "Bearer " + TestTokens.issue("CATALOG_MANAGER"))
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{\"name\":\"Stable\",\"price\":100,\"sku\":\"STABLE-1\"}"))
            .andExpect(status().isCreated())
            .andReturn();
    UUID stable =
        UUID.fromString(
            json.readTree(response.getResponse().getContentAsString()).get("id").asString());
    mvc.perform(get("/api/products/INTERNAL-1")).andExpect(jsonPath("$.stock").value(0));
    mvc.perform(get("/api/products/STABLE-1")).andExpect(jsonPath("$.stock").value(0));
    IntegrationTestBeans.resetReadCommands();
    projectStock.project(List.of(new StockLevel(id, 7, 1), new StockLevel(stable, 0, 1)));
    assertThat(IntegrationTestBeans.readCommands()).isZero();
    mvc.perform(get("/api/products/INTERNAL-1")).andExpect(jsonPath("$.stock").value(7));
    assertThat(IntegrationTestBeans.readCommands()).isEqualTo(1);
    mvc.perform(get("/api/products/STABLE-1")).andExpect(jsonPath("$.stock").value(0));
    assertThat(IntegrationTestBeans.readCommands()).isEqualTo(1);
  }

  @Test
  @DisplayName("Ruta de stock retirada rechaza identidad de servicio")
  void should_update_available_stock_when_service_projects_it() throws Exception {
    IntegrationTestBeans.resetReadCommands();
    mvc.perform(get("/api/products/INTERNAL-1")).andExpect(jsonPath("$.stock").value(0));
    assertThat(IntegrationTestBeans.readCommands()).isEqualTo(1);
    mvc.perform(get("/api/products/INTERNAL-1")).andExpect(jsonPath("$.stock").value(0));
    assertThat(IntegrationTestBeans.readCommands()).isEqualTo(1);
    // El token de servicio ya no escribe stock por HTTP: la ruta está retirada y denegada.
    project(TestTokens.issueService(), stock(id, 7))
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.type").value("https://api.master-acdc.dev/problems/forbidden"));
    mvc.perform(get("/api/products/INTERNAL-1")).andExpect(jsonPath("$.stock").value(0));
    projectStock.project(List.of(new StockLevel(id, 7, 1)));
    mvc.perform(get("/api/products/INTERNAL-1")).andExpect(jsonPath("$.stock").value(7));
  }

  @Test
  @DisplayName("Proyección de stock sin permiso")
  void should_reject_stock_projection_when_user_token_is_used() throws Exception {
    project(TestTokens.issue("ADMIN"), stock(id, 7))
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.type").value("https://api.master-acdc.dev/problems/forbidden"));
    mvc.perform(get("/api/products/INTERNAL-1")).andExpect(jsonPath("$.stock").value(0));
  }

  @Test
  @DisplayName("Ruta de stock retirada exige autenticación")
  void should_reject_stock_projection_when_token_is_missing() throws Exception {
    mvc.perform(
            put("/internal/catalog/stock")
                .contentType(MediaType.APPLICATION_JSON)
                .content(stock(id, 7)))
        .andExpect(status().isUnauthorized())
        .andExpect(header().exists("WWW-Authenticate"))
        .andExpect(jsonPath("$.type").value("https://api.master-acdc.dev/problems/unauthorized"));
    mvc.perform(get("/api/products/INTERNAL-1")).andExpect(jsonPath("$.stock").value(0));
  }

  @Test
  @DisplayName("Proyección ignora productos desconocidos")
  void should_update_known_product_when_projection_includes_unknown_product() throws Exception {
    projectStock.project(
        List.of(new StockLevel(id, 5, 1), new StockLevel(UUID.randomUUID(), 9, 1)));
    mvc.perform(get("/api/products/INTERNAL-1")).andExpect(jsonPath("$.stock").value(5));
    assertThat(mongo.findAll(CatalogProduct.class)).hasSize(1);
  }

  @Test
  @DisplayName("Token de servicio no accede como usuario a catálogo")
  void should_reject_price_query_when_service_token_is_used() throws Exception {
    var result =
        mvc.perform(
                get("/internal/catalog/prices")
                    .param("ids", id.toString())
                    .header("Authorization", "Bearer " + TestTokens.issueService()))
            .andExpect(status().isForbidden())
            .andExpect(jsonPath("$.type").value("https://api.master-acdc.dev/problems/forbidden"))
            .andReturn();
    assertThat(result.getResponse().getStatus()).isEqualTo(403);
  }

  private org.springframework.test.web.servlet.ResultActions project(String token, String payload)
      throws Exception {
    return mvc.perform(
        put("/internal/catalog/stock")
            .header("Authorization", "Bearer " + token)
            .contentType(MediaType.APPLICATION_JSON)
            .content(payload));
  }

  private static String stock(UUID id, int available) {
    return "[" + stockEntry(id, available) + "]";
  }

  private static String stockEntry(UUID id, int available) {
    return "{\"productId\":\"" + id + "\",\"available\":" + available + "}";
  }
}

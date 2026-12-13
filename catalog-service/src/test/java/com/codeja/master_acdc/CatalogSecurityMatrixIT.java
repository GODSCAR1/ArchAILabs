package com.codeja.master_acdc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.bson.Document;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.ObjectMapper;

/**
 * Matriz de seguridad de catalog-service (lab S23, ADR 0011 y ADR 0017 §7). Zona protegida: la
 * cambia una persona. Todo endpoint nuevo del servicio añade aquí su fila con anónimo, los cuatro
 * roles de usuario y el token de servicio. Un 401 o 403 es un ProblemDetail y no cambia los datos.
 */
class CatalogSecurityMatrixIT extends IntegrationTest {
  private static final String PROBLEMS = "https://api.master-acdc.dev/problems/";
  private static final String SKU = "MATRIX-1";
  private static final List<String> ROLES =
      List.of("Anónimo", "CUSTOMER", "CATALOG_MANAGER", "SUPPORT", "ADMIN", "SERVICE");

  enum Endpoint {
    PRODUCT("GET /api/products/{sku}", 200, 200, 200, 200, 200, 200),
    SEARCH("GET /api/products", 200, 200, 200, 200, 200, 200),
    // Lab S24: ranking leído solo de product_sales_view; público como el buscador y la ficha.
    BEST_SELLERS("GET /api/products/best-sellers", 200, 200, 200, 200, 200, 200),
    REVIEWS("GET /api/products/{sku}/reviews", 200, 200, 200, 200, 200, 200),
    CREATE_PRODUCT("POST /api/products", 401, 403, 201, 403, 201, 403),
    EDIT_PRODUCT("PUT /api/products/{id}", 401, 403, 200, 403, 200, 403),
    PRICES("GET /internal/catalog/prices?ids={id}", 401, 200, 200, 200, 200, 403),
    PRODUCTS("GET /internal/catalog/products?ids={id}", 401, 200, 200, 200, 200, 403),
    // Lab S24 (ADR 0020): ruta retirada y denegada a todos, también al token de servicio.
    STOCK("PUT /internal/catalog/stock", 401, 403, 403, 403, 403, 403),
    // Lab S26: Actuator vive en el puerto de gestión (ServiceMetricsContractIT);
    // el principal no lo sirve.
    HEALTH("GET /actuator/health", 404, 404, 404, 404, 404, 404);

    private final String label;
    private final int[] codes;

    Endpoint(String label, int... codes) {
      this.label = label;
      this.codes = codes;
    }

    @Override
    public String toString() {
      return label;
    }
  }

  // Lab S24: con BEST_SELLERS un único switch superaba la complejidad ciclomática de PMD (11 > 10).
  // Las
  // peticiones con cuerpo van en su propio método; la matriz y sus casos no cambian.
  private static final Set<Endpoint> WITH_BODY =
      EnumSet.of(Endpoint.CREATE_PRODUCT, Endpoint.EDIT_PRODUCT, Endpoint.STOCK);

  @Autowired private MockMvc mvc;
  @Autowired private MongoTemplate mongo;
  @Autowired private ObjectMapper json;

  private UUID product;

  static Stream<Arguments> matrix() {
    return Stream.of(Endpoint.values())
        .flatMap(
            endpoint ->
                IntStream.range(0, ROLES.size())
                    .mapToObj(
                        index -> Arguments.of(endpoint, ROLES.get(index), endpoint.codes[index])));
  }

  @BeforeEach
  void createProduct() throws Exception {
    String fixture = json.writeValueAsString(Map.of("name", "Matriz", "price", 100, "sku", SKU));
    var created =
        mvc.perform(
                post("/api/products")
                    .header("Authorization", "Bearer " + TestTokens.issue("CATALOG_MANAGER"))
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(fixture))
            .andExpect(status().isCreated())
            .andReturn();
    var body = json.readTree(created.getResponse().getContentAsString());
    product = UUID.fromString(body.get("id").asString());
  }

  @ParameterizedTest(name = "{0} × {1}")
  @MethodSource("matrix")
  @DisplayName("Matriz de acceso de catalog-service")
  void should_enforce_matrix_when_endpoint_is_called_with_role(
      Endpoint endpoint, String role, int code) throws Exception {
    var request = request(endpoint);
    if (!"Anónimo".equals(role)) {
      request.header("Authorization", "Bearer " + bearer(role));
    }
    var before = snapshot();
    var result = mvc.perform(request).andExpect(status().is(code));
    if (code >= 400) {
      // Lab S26: Actuator ya no está en el puerto principal; su 404 no es un problema de la API.
      if (endpoint != Endpoint.HEALTH) {
        String type = PROBLEMS + (code == 401 ? "unauthorized" : "forbidden");
        result
            .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
            .andExpect(jsonPath("$.type").value(type));
      }
      assertThat(snapshot()).isEqualTo(before);
    }
  }

  private static String bearer(String role) {
    return "SERVICE".equals(role) ? TestTokens.issueService() : TestTokens.issue(role);
  }

  private MockHttpServletRequestBuilder request(Endpoint endpoint) throws Exception {
    return WITH_BODY.contains(endpoint) ? requestWithBody(endpoint) : requestWithoutBody(endpoint);
  }

  private MockHttpServletRequestBuilder requestWithoutBody(Endpoint endpoint) {
    return switch (endpoint) {
      case PRODUCT -> get("/api/products/{sku}", SKU);
      case SEARCH -> get("/api/products");
      case BEST_SELLERS -> get("/api/products/best-sellers");
      case REVIEWS -> get("/api/products/{sku}/reviews", SKU);
      case PRICES -> get("/internal/catalog/prices").param("ids", product.toString());
      case PRODUCTS -> get("/internal/catalog/products").param("ids", product.toString());
      case HEALTH -> get("/actuator/health");
      default -> throw new IllegalArgumentException("Petición con cuerpo: " + endpoint);
    };
  }

  private MockHttpServletRequestBuilder requestWithBody(Endpoint endpoint) throws Exception {
    return switch (endpoint) {
      case CREATE_PRODUCT ->
          post("/api/products")
              .contentType(MediaType.APPLICATION_JSON)
              .content(
                  json.writeValueAsString(Map.of("name", "Nuevo", "price", 100, "sku", newSku())));
      case EDIT_PRODUCT ->
          put("/api/products/{id}", product)
              .contentType(MediaType.APPLICATION_JSON)
              .content(
                  json.writeValueAsString(Map.of("name", "Editado", "price", 200, "version", 0)));
      case STOCK ->
          put("/internal/catalog/stock")
              .contentType(MediaType.APPLICATION_JSON)
              .content(
                  json.writeValueAsString(
                      List.of(Map.of("productId", product.toString(), "available", 5))));
      default -> throw new IllegalArgumentException("Petición sin cuerpo: " + endpoint);
    };
  }

  private static String newSku() {
    return "M-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase(Locale.ROOT);
  }

  /** Todos los documentos de todas las colecciones: un rechazo no puede cambiar nada. */
  private List<String> snapshot() {
    return mongo.getCollectionNames().stream()
        .filter(name -> !name.startsWith("system."))
        .sorted()
        .flatMap(
            name ->
                mongo
                    .getCollection(name)
                    .find()
                    .sort(new Document("_id", 1))
                    .into(new ArrayList<>())
                    .stream()
                    .map(document -> name + ":" + document.toJson()))
        .toList();
  }
}

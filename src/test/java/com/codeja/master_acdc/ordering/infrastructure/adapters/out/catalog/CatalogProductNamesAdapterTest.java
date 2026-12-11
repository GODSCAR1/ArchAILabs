package com.codeja.master_acdc.ordering.infrastructure.adapters.out.catalog;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.codeja.master_acdc.ordering.domain.exception.CatalogUnavailableException;
import com.codeja.master_acdc.ordering.infrastructure.adapters.out.catalog.CatalogProductsClient.Product;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatusCode;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.ResourceAccessException;

class CatalogProductNamesAdapterTest {
  private final UUID id = UUID.randomUUID();

  @Test
  @DisplayName("Los nombres repetidos se devuelven una vez")
  void should_return_names_when_catalog_responds() {
    var adapter = new CatalogProductNamesAdapter(ids -> List.of(new Product(id, "SKU", "Nombre")));

    assertThat(adapter.findByIds(List.of(id, id))).contains(Map.of(id, "Nombre"));
  }

  @Test
  @DisplayName("Un 4xx de nombres sigue tolerándose sin nombres")
  void should_hide_names_when_catalog_rejects_with_4xx() {
    var adapter =
        new CatalogProductNamesAdapter(
            ids -> {
              throw new HttpClientErrorException(HttpStatusCode.valueOf(403));
            });

    assertThat(adapter.findByIds(List.of(id))).isEmpty();
  }

  @Test
  @DisplayName("Un 5xx o un fallo de transporte cuentan como Catálogo no disponible")
  void should_report_unavailability_when_catalog_fails() {
    var adapter =
        new CatalogProductNamesAdapter(
            ids -> {
              throw new ResourceAccessException("connection reset");
            });

    assertThatThrownBy(() -> adapter.findByIds(List.of(id)))
        .isInstanceOf(CatalogUnavailableException.class);
  }

  @Test
  @DisplayName("Sin nombres el pedido se crea: el fallback devuelve vacío")
  void should_hide_names_when_catalog_is_unavailable() {
    var adapter = new CatalogProductNamesAdapter(ids -> List.of());

    assertThat(
            adapter.noNames(
                List.of(id), new CatalogUnavailableException(new IllegalStateException())))
        .isEmpty();
  }

  @Test
  @DisplayName("El circuito abierto no espera el timeout de nombres")
  void should_hide_names_when_circuit_is_open() {
    var adapter = new CatalogProductNamesAdapter(ids -> List.of());
    var rejected =
        CallNotPermittedException.createCallNotPermittedException(
            CircuitBreaker.ofDefaults("catalog"));

    assertThat(adapter.noNames(List.of(id), rejected)).isEmpty();
  }
}

package com.codeja.master_acdc.ordering.infrastructure.adapters.in.web;

import static org.assertj.core.api.Assertions.assertThat;

import com.codeja.master_acdc.ordering.domain.exception.CatalogUnavailableException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

class OrderExceptionHandlerTest {
  @Test
  @DisplayName("El 503 de Catálogo informa el tiempo de espera que trae la excepción")
  void should_write_retry_after_when_catalog_is_unavailable() {
    var response =
        new OrderExceptionHandler().handleCatalogUnavailable(new CatalogUnavailableException(7));

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
    assertThat(response.getHeaders().getFirst("Retry-After")).isEqualTo("7");
  }

  @Test
  @DisplayName("Un fallo suelto de Catálogo pide reintentar en un segundo")
  void should_default_retry_after_when_catalog_fails_without_open_circuit() {
    var response =
        new OrderExceptionHandler()
            .handleCatalogUnavailable(new CatalogUnavailableException(new IllegalStateException()));

    assertThat(response.getHeaders().getFirst("Retry-After")).isEqualTo("1");
  }
}

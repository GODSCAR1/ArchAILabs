package com.codeja.master_acdc.ordering.infrastructure.adapters.in.web;

import com.codeja.master_acdc.ordering.application.port.RetryCheckoutCompensationUseCase;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import java.net.URI;
import java.util.UUID;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

/** Relanzamiento administrativo de una compensación atascada. */
@RestController
class CheckoutCompensationController {
  private final RetryCheckoutCompensationUseCase retry;

  CheckoutCompensationController(RetryCheckoutCompensationUseCase retry) {
    this.retry = retry;
  }

  @PostMapping("/api/orders/{id}/checkout/compensation-retry")
  @Operation(
      summary = "Relanza la compensación atascada de una compra",
      description =
          "Solo desde COMPENSATION_STUCK reactiva el paso conservado y su plazo. Confirma la"
              + " operación durable antes de responder; no ejecuta una nueva reserva ni captura.")
  @ApiResponse(
      responseCode = "202",
      description = "Relanzamiento durable confirmado, sin cuerpo",
      headers =
          @io.swagger.v3.oas.annotations.headers.Header(
              name = "Location",
              description = "Ruta de consulta de soporte del pedido relanzado",
              schema =
                  @Schema(
                      type = "string",
                      example = "/api/orders/00000000-0000-0000-0000-000000000001/support")))
  @ApiResponse(
      responseCode = "404",
      description = "No existe la compra solicitada",
      content =
          @Content(
              mediaType = "application/problem+json",
              schema = @Schema(implementation = ProblemDetail.class)))
  @ApiResponse(
      responseCode = "409",
      description = "La compra no está atascada o el progreso cambió concurrentemente",
      content =
          @Content(
              mediaType = "application/problem+json",
              schema = @Schema(implementation = ProblemDetail.class)))
  @ApiResponse(
      responseCode = "503",
      description = "El almacenamiento del checkout no está disponible",
      content =
          @Content(
              mediaType = "application/problem+json",
              schema = @Schema(implementation = ProblemDetail.class)))
  public ResponseEntity<Void> retry(
      @Parameter(description = "Identificador del pedido", required = true) @PathVariable("id")
          String id) {
    UUID orderId = OrderWebMapper.orderId(id);
    retry.retry(orderId);
    return ResponseEntity.accepted()
        .location(URI.create("/api/orders/" + orderId + "/support"))
        .build();
  }
}

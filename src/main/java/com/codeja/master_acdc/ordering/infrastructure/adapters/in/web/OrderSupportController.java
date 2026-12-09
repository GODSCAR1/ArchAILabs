package com.codeja.master_acdc.ordering.infrastructure.adapters.in.web;

import com.codeja.master_acdc.ordering.application.port.GetOrderSupportUseCase;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.headers.Header;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

/** Consulta de soporte: solo la vista proyectada, eventualmente consistente. */
@RestController
class OrderSupportController {
  private final GetOrderSupportUseCase support;

  OrderSupportController(GetOrderSupportUseCase support) {
    this.support = support;
  }

  @GetMapping(value = "/api/orders/{id}/support", produces = "application/json")
  @Operation(
      summary = "Consulta el historial y el último progreso proyectados",
      description =
          "Lee exclusivamente la vista de detalle: la respuesta es eventualmente consistente y no"
              + " representa el estado vivo de la SAGA. saga=null significa ausencia de información"
              + " proyectada, no que la compra no exista.")
  @ApiResponse(responseCode = "200", description = "Vista completa, eventualmente consistente")
  @ApiResponse(
      responseCode = "404",
      description = "No existe una vista para el identificador",
      content =
          @Content(
              mediaType = "application/problem+json",
              schema = @Schema(implementation = ProblemDetail.class)))
  @ApiResponse(
      responseCode = "503",
      description = "La vista existe pero aún no está completa",
      headers = @Header(name = "Retry-After", schema = @Schema(type = "string", example = "1")),
      content =
          @Content(
              mediaType = "application/problem+json",
              schema = @Schema(implementation = ProblemDetail.class)))
  public OrderSupportResponse support(
      @Parameter(description = "Identificador del pedido", required = true) @PathVariable("id")
          String id) {
    return OrderSupportWebMapper.response(support.get(OrderWebMapper.orderId(id)));
  }
}

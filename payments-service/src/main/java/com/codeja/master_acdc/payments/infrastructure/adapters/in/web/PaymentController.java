package com.codeja.master_acdc.payments.infrastructure.adapters.in.web;

import com.codeja.master_acdc.TraceId;
import com.codeja.master_acdc.payments.application.port.AuthorizePaymentUseCase;
import com.codeja.master_acdc.payments.domain.model.AuthorizationResult;
import com.codeja.master_acdc.payments.infrastructure.adapters.in.web.PaymentWebMapper.PaymentRequest;
import com.codeja.master_acdc.payments.infrastructure.adapters.in.web.PaymentWebMapper.PaymentResponse;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import jakarta.validation.Valid;
import java.net.URI;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/payments/authorizations")
class PaymentController {
  private final AuthorizePaymentUseCase authorizations;

  PaymentController(AuthorizePaymentUseCase authorizations) {
    this.authorizations = authorizations;
  }

  @PostMapping(produces = "application/json")
  @ApiResponses({
    @ApiResponse(
        responseCode = "200",
        content =
            @Content(
                mediaType = "application/json",
                schema = @Schema(implementation = PaymentResponse.class))),
    @ApiResponse(
        responseCode = "400",
        description = "Solicitud inválida",
        content =
            @Content(
                mediaType = "application/problem+json",
                schema = @Schema(implementation = ProblemDetail.class))),
    @ApiResponse(
        responseCode = "402",
        description = "Pago rechazado",
        content =
            @Content(
                mediaType = "application/problem+json",
                schema = @Schema(implementation = ProblemDetail.class))),
    @ApiResponse(
        responseCode = "409",
        description = "Conflicto de idempotencia",
        content =
            @Content(
                mediaType = "application/problem+json",
                schema = @Schema(implementation = ProblemDetail.class)))
  })
  ResponseEntity<?> authorize(
      @AuthenticationPrincipal Jwt jwt,
      @RequestHeader("Idempotency-Key") String key,
      @Valid @RequestBody PaymentRequest body) {
    if (key.isBlank() || key.length() > 255) {
      return ResponseEntity.badRequest().body(problem(HttpStatus.BAD_REQUEST, "invalid-request"));
    }
    AuthorizationResult result =
        authorizations.authorize(PaymentWebMapper.request(jwt.getSubject(), key, body));
    return switch (result) {
      case AUTHORIZED -> ResponseEntity.ok(new PaymentResponse("AUTHORIZED"));
      case DECLINED ->
          ResponseEntity.status(HttpStatus.PAYMENT_REQUIRED)
              .body(problem(HttpStatus.PAYMENT_REQUIRED, "payment-declined"));
      case CONFLICT ->
          ResponseEntity.status(HttpStatus.CONFLICT)
              .body(problem(HttpStatus.CONFLICT, "idempotency-conflict"));
    };
  }

  private static ProblemDetail problem(HttpStatus status, String type) {
    ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, type);
    problem.setType(URI.create("https://api.master-acdc.dev/problems/" + type));
    TraceId.add(problem);
    return problem;
  }
}

package com.codeja.master_acdc.identity.infrastructure.adapters.in.web;

import com.codeja.master_acdc.identity.application.port.RegisterUseCase;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class AuthController {
  private final RegisterUseCase register;

  public AuthController(RegisterUseCase register) {
    this.register = register;
  }

  @PostMapping(value = "/api/auth/register", produces = "application/json")
  @ApiResponse(
      responseCode = "201",
      description = "Cuenta registrada",
      content = @Content(schema = @Schema(implementation = RegistrationResponseSchema.class)))
  public ResponseEntity<Map<String, UUID>> register(@RequestBody RegisterRequest request) {
    UUID id = register.register(IdentityWebMapper.toRegistration(request));
    return ResponseEntity.status(201).body(IdentityWebMapper.registrationResponse(id));
  }
}

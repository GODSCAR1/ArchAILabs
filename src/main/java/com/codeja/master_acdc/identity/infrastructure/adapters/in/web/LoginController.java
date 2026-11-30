package com.codeja.master_acdc.identity.infrastructure.adapters.in.web;

import com.codeja.master_acdc.identity.application.port.LoginUseCase;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.Map;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class LoginController {
  private final LoginUseCase login;
  private final IdentityCookies cookies;

  public LoginController(LoginUseCase login, IdentityCookies cookies) {
    this.login = login;
    this.cookies = cookies;
  }

  @PostMapping(value = "/api/auth/login", produces = "application/json")
  @ApiResponse(
      responseCode = "200",
      description = "Sesión iniciada",
      content = @Content(schema = @Schema(implementation = TokenResponseSchema.class)))
  public Map<String, Object> login(
      @RequestBody LoginRequest request,
      HttpServletRequest servletRequest,
      HttpServletResponse response) {
    var result = login.login(IdentityWebMapper.toLogin(request));
    cookies.writeLogin(result, servletRequest, response);
    return IdentityWebMapper.loginResponse(result);
  }
}

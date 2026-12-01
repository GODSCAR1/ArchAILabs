package com.codeja.master_acdc.identity.infrastructure.adapters.in.web;

import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class JwksController {
  private final RSAKey key;

  public JwksController(RSAKey key) {
    this.key = key;
  }

  @GetMapping(value = "/.well-known/jwks.json", produces = "application/json")
  public Map<String, Object> keys() {
    return new JWKSet(key.toPublicJWK()).toJSONObject();
  }
}

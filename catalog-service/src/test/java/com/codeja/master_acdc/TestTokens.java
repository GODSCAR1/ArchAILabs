package com.codeja.master_acdc;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.UUID;

public final class TestTokens {
  private static final RSAKey KEY = generateKey();

  private TestTokens() {}

  public static String jwks() {
    return new JWKSet(KEY.toPublicJWK()).toString();
  }

  public static String issue(String... roles) {
    return sign("master-acdc-api", UUID.randomUUID().toString(), roles);
  }

  /** Token de servicio del ADR 0017 §7: audiencia catalog-service, sujeto ordering-service. */
  public static String issueService() {
    return sign("catalog-service", "ordering-service", "SERVICE");
  }

  private static String sign(String audience, String subject, String... roles) {
    Instant now = Instant.now();
    JWTClaimsSet claims =
        new JWTClaimsSet.Builder()
            .issuer("https://api.master-acdc.dev")
            .audience(audience)
            .subject(subject)
            .issueTime(Date.from(now))
            .expirationTime(Date.from(now.plusSeconds(900)))
            .jwtID(UUID.randomUUID().toString())
            .claim("roles", List.of(roles))
            .claim("sv", 0)
            .build();
    SignedJWT jwt =
        new SignedJWT(
            new JWSHeader.Builder(JWSAlgorithm.RS256).keyID(KEY.getKeyID()).build(), claims);
    try {
      jwt.sign(new RSASSASigner(KEY));
      return jwt.serialize();
    } catch (JOSEException e) {
      throw new IllegalStateException("Cannot sign test token", e);
    }
  }

  private static RSAKey generateKey() {
    try {
      return new RSAKeyGenerator(2048).keyID(UUID.randomUUID().toString()).generate();
    } catch (JOSEException e) {
      throw new IllegalStateException("Cannot generate test key", e);
    }
  }
}

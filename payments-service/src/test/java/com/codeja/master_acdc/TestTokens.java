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

  public static String issue(String subject, String... roles) {
    return issueForAudience(subject, "master-acdc-api", roles);
  }

  public static String issueForAudience(String subject, String audience, String... roles) {
    return issueWithKey(KEY, subject, audience, roles);
  }

  public static String issueWithUnknownKey(String subject) {
    return issueWithKey(generateKey(), subject, "master-acdc-api", "CUSTOMER");
  }

  private static String issueWithKey(RSAKey key, String subject, String audience, String... roles) {
    Instant now = Instant.now();
    JWTClaimsSet.Builder builder =
        new JWTClaimsSet.Builder()
            .issuer("https://api.master-acdc.dev")
            .audience(audience)
            .subject(subject)
            .issueTime(Date.from(now))
            .expirationTime(Date.from(now.plusSeconds(900)))
            .jwtID(UUID.randomUUID().toString())
            .claim("sv", 0);
    if (roles.length > 0) {
      builder.claim("roles", List.of(roles));
    }
    JWTClaimsSet claims = builder.build();
    SignedJWT jwt =
        new SignedJWT(
            new JWSHeader.Builder(JWSAlgorithm.RS256).keyID(key.getKeyID()).build(), claims);
    try {
      jwt.sign(new RSASSASigner(key));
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

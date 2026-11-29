package com.codeja.master_acdc.identity.infrastructure.adapters.out.inventory;

import com.codeja.master_acdc.inventory.api.ServiceTokens;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;

public final class ServiceTokenAdapter implements ServiceTokens {
  private final JwtEncoder encoder;
  private final Clock clock;
  private final Settings settings;

  public ServiceTokenAdapter(JwtEncoder encoder, Clock clock, Settings settings) {
    this.encoder = encoder;
    this.clock = clock;
    this.settings = settings;
  }

  @Override
  public String issue() {
    var now = clock.instant();
    var claims =
        JwtClaimsSet.builder()
            .issuer(settings.issuer())
            .subject("ordering-service")
            .audience(List.of(settings.audience()))
            .issuedAt(now)
            .expiresAt(now.plus(settings.ttl()))
            .claim("roles", List.of("SERVICE"))
            .build();
    var header = JwsHeader.with(SignatureAlgorithm.RS256).keyId(settings.kid()).build();
    return encoder.encode(JwtEncoderParameters.from(header, claims)).getTokenValue();
  }

  public record Settings(
      String issuer, String audience, Duration ttl, String kid, String userAudience) {
    public Settings {
      if (audience.isBlank() || audience.equals(userAudience) || ttl.isNegative() || ttl.isZero()) {
        throw new IllegalArgumentException("Invalid service token audience or lifetime");
      }
    }
  }
}

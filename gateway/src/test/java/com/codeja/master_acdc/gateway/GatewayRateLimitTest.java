package com.codeja.master_acdc.gateway;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.bucket4j.Bucket;
import io.github.bucket4j.TimeMeter;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;

class GatewayRateLimitTest {
  @Test
  @DisplayName("Cupo de pedidos se repone")
  void should_refill_bucket_when_one_minute_has_elapsed() {
    var time = new AtomicLong();
    var meter =
        new TimeMeter() {
          @Override
          public long currentTimeNanos() {
            return time.get();
          }

          @Override
          public boolean isWallClockBased() {
            return false;
          }
        };
    var bucket =
        Bucket.builder()
            .withCustomTimePrecision(meter)
            .addLimit(GatewayRoutes.intervalBucket(60).getBandwidths()[0])
            .build();
    assertThat(bucket.tryConsume(60)).isTrue();
    time.set(Duration.ofSeconds(59).toNanos());
    assertThat(bucket.tryConsume(1)).isFalse();
    time.set(Duration.ofMinutes(1).toNanos());
    assertThat(bucket.tryConsume(60)).isTrue();
  }

  @Test
  void should_use_subject_when_principal_is_jwt() {
    var jwt = Jwt.withTokenValue("value").header("alg", "RS256").subject("buyer").build();
    assertThat(GatewayRoutes.orderKey(new JwtAuthenticationToken(jwt))).isEqualTo("orders:buyer");
  }

  @Test
  void should_reject_key_when_principal_is_not_jwt() {
    assertThat(GatewayRoutes.orderKey(new TestingAuthenticationToken("user", "credential")))
        .isNull();
    assertThat(GatewayRoutes.orderKey(null)).isNull();
  }
}

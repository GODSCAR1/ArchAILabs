package com.codeja.master_acdc.catalog.infrastructure.config;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.jwt.Jwt;

class CatalogSecurityConfigurationTest {
  @Test
  void should_reject_token_when_audience_is_absent() {
    Jwt token = Jwt.withTokenValue("test").header("alg", "RS256").subject("user").build();

    assertThat(
            CatalogSecurityConfiguration.audienceValidator("catalog").validate(token).hasErrors())
        .isTrue();
  }

  @Test
  void should_accept_only_expected_audience_when_audience_is_present() {
    Jwt token =
        Jwt.withTokenValue("test")
            .header("alg", "RS256")
            .subject("user")
            .audience(java.util.List.of("catalog"))
            .build();

    assertThat(
            CatalogSecurityConfiguration.audienceValidator("catalog").validate(token).hasErrors())
        .isFalse();
    assertThat(CatalogSecurityConfiguration.audienceValidator("other").validate(token).hasErrors())
        .isTrue();
  }
}

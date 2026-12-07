package com.codeja.master_acdc.gateway;

import org.springframework.boot.http.client.JdkClientHttpRequestFactoryBuilder;
import org.springframework.boot.http.client.autoconfigure.ClientHttpRequestFactoryBuilderCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Spring Framework 7 añade Accept-Encoding y descomprime por defecto, alterando el ETag del
 * servicio; se desactiva para que la compresión la negocien cliente y servicio, no el proxy.
 */
@Configuration
class GatewayHttpClientConfiguration {
  @Bean
  ClientHttpRequestFactoryBuilderCustomizer<JdkClientHttpRequestFactoryBuilder>
      noTransparentCompression() {
    return builder -> builder.withCustomizer(factory -> factory.enableCompression(false));
  }
}

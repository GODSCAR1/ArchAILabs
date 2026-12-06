package com.codeja.master_acdc;

import com.codeja.master_acdc.ordering.OrderMongoCommandCapture;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.apache.kafka.clients.admin.NewTopic;
import org.springframework.boot.mongodb.autoconfigure.MongoClientSettingsBuilderCustomizer;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.kafka.config.TopicBuilder;

@TestConfiguration(proxyBeanMethods = false)
public class IntegrationTestBeans {
  @Bean
  MongoClientSettingsBuilderCustomizer orderMongoCommandListener() {
    return builder -> builder.addCommandListener(new OrderMongoCommandCapture());
  }

  // Lab S22: ordering.checkout-replies lo declara el orquestador en producción. Pagos declara
  // payments.checkout-commands en su servicio; los IT del monolito no levantan payments-service y
  // lo crean aquí, con la configuración de docs/events.md.
  @Bean
  NewTopic paymentsCheckoutCommandsTopic() {
    return TopicBuilder.name("payments.checkout-commands")
        .partitions(6)
        .replicas(1)
        .config("retention.ms", "604800000")
        .config("retention.bytes", "-1")
        .config("cleanup.policy", "delete")
        .build();
  }

  @Bean
  @Primary
  Path testExportDirectory() throws IOException {
    Path directory = Files.createTempDirectory("exports-test-");
    directory.toFile().deleteOnExit();
    return directory;
  }
}

package com.codeja.master_acdc;

import com.codeja.master_acdc.ordering.OrderMongoCommandCapture;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.springframework.boot.mongodb.autoconfigure.MongoClientSettingsBuilderCustomizer;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;

@TestConfiguration(proxyBeanMethods = false)
public class IntegrationTestBeans {
  @Bean
  MongoClientSettingsBuilderCustomizer orderMongoCommandListener() {
    return builder -> builder.addCommandListener(new OrderMongoCommandCapture());
  }

  @Bean
  @Primary
  Path testExportDirectory() throws IOException {
    Path directory = Files.createTempDirectory("exports-test-");
    directory.toFile().deleteOnExit();
    return directory;
  }
}

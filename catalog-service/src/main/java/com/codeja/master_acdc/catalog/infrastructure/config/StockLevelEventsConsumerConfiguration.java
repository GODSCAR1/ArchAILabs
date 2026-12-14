package com.codeja.master_acdc.catalog.infrastructure.config;

import com.codeja.master_acdc.catalog.application.port.ProjectCatalogStockUseCase;
import com.codeja.master_acdc.catalog.infrastructure.adapters.in.messaging.StockLevelEventMessage;
import com.codeja.master_acdc.catalog.infrastructure.adapters.in.messaging.StockLevelEventsListener;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.observation.ObservationRegistry;
import java.util.HashMap;
import java.util.Map;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.springframework.boot.kafka.autoconfigure.KafkaConnectionDetails;
import org.springframework.boot.kafka.autoconfigure.KafkaProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.ConcurrentKafkaListenerContainerFactory;
import org.springframework.kafka.core.DefaultKafkaConsumerFactory;
import org.springframework.kafka.core.MicrometerConsumerListener;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.kafka.support.serializer.ErrorHandlingDeserializer;
import org.springframework.kafka.support.serializer.JacksonJsonDeserializer;

/**
 * Consumidor independiente de {@code inventory.stock-levels}: grupo propio, deserializador propio y
 * el mismo manejador de errores que los eventos de Pedidos. No cambia el grupo ni el tipo por
 * defecto del consumidor de Pedidos (ADR 0020).
 */
@Configuration
public class StockLevelEventsConsumerConfiguration {
  @Bean(StockLevelEventsListener.STOCK_LEVELS_FACTORY)
  ConcurrentKafkaListenerContainerFactory<String, StockLevelEventMessage>
      stockLevelEventsContainerFactory(
          KafkaProperties properties,
          KafkaConnectionDetails connectionDetails,
          DefaultErrorHandler orderEventsErrorHandler,
          ObservationRegistry observations,
          MeterRegistry meterRegistry) {
    Map<String, Object> consumer = new HashMap<>(properties.buildConsumerProperties());
    consumer.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, connectionDetails.getBootstrapServers());
    consumer.put(ConsumerConfig.GROUP_ID_CONFIG, StockLevelEventsListener.STOCK_LEVELS_GROUP);
    consumer.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
    consumer.put(ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, false);
    consumer.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class);
    consumer.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, ErrorHandlingDeserializer.class);
    consumer.put(ErrorHandlingDeserializer.VALUE_DESERIALIZER_CLASS, JacksonJsonDeserializer.class);
    consumer.put(
        JacksonJsonDeserializer.VALUE_DEFAULT_TYPE, StockLevelEventMessage.class.getName());
    consumer.put(JacksonJsonDeserializer.USE_TYPE_INFO_HEADERS, false);
    consumer.put(
        JacksonJsonDeserializer.TRUSTED_PACKAGES,
        "com.codeja.master_acdc.catalog.infrastructure.adapters.in.messaging");
    ConcurrentKafkaListenerContainerFactory<String, StockLevelEventMessage> factory =
        new ConcurrentKafkaListenerContainerFactory<>();
    DefaultKafkaConsumerFactory<String, StockLevelEventMessage> consumerFactory =
        new DefaultKafkaConsumerFactory<>(consumer);
    consumerFactory.addListener(new MicrometerConsumerListener<>(meterRegistry));
    factory.setConsumerFactory(consumerFactory);
    factory.getContainerProperties().setObservationRegistry(observations);
    factory.getContainerProperties().setObservationEnabled(true);
    factory.setCommonErrorHandler(orderEventsErrorHandler);
    return factory;
  }

  @Bean
  StockLevelEventsListener stockLevelEventsListener(ProjectCatalogStockUseCase projectStock) {
    return new StockLevelEventsListener(projectStock);
  }
}

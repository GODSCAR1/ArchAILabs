package com.codeja.master_acdc.ordering;

import com.codeja.master_acdc.ordering.CheckoutPaymentsParticipant.Connections;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;
import java.util.concurrent.ExecutionException;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.ConsumerGroupDescription;
import org.apache.kafka.clients.admin.OffsetSpec;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.consumer.OffsetAndMetadata;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.errors.GroupIdNotFoundException;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.postgresql.PGConnection;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

/**
 * Preparación administrativa de la sesión del participante: recrea la base y el rol fijos, fija la
 * frontera del grupo antes de arrancar el JAR y consulta sus miembros.
 */
final class CheckoutPaymentsDatabase {
  private CheckoutPaymentsDatabase() {}

  static void recreate(Connections connections) {
    DriverManagerDataSource admin = adminSource(connections);
    JdbcTemplate jdbc = new JdbcTemplate(admin);
    jdbc.execute("drop database if exists payments_checkout_it");
    jdbc.execute("drop role if exists payments_checkout_it_owner");
    jdbc.execute("create role payments_checkout_it_owner login");
    jdbc.execute("create database payments_checkout_it owner payments_checkout_it_owner");
    try (Connection connection = admin.getConnection()) {
      connection
          .unwrap(PGConnection.class)
          .alterUserPassword(
              CheckoutPaymentsParticipant.OWNER,
              connections.database().adminPassword().toCharArray(),
              null);
    } catch (SQLException failure) {
      throw new IllegalStateException(
          "No pude fijar la contraseña del rol del observador", failure);
    }
  }

  static void pinOffsets(String bootstrapServers, String topic, String group, int partitions) {
    try (Admin admin = Admin.create(Map.of("bootstrap.servers", bootstrapServers))) {
      List<TopicPartition> topicPartitions = partitions(admin, topic);
      if (topicPartitions.size() != partitions) {
        throw new IllegalStateException(
            topic + " tiene " + topicPartitions.size() + " particiones, esperaba " + partitions);
      }
      Map<TopicPartition, OffsetSpec> latest = new HashMap<>();
      topicPartitions.forEach(partition -> latest.put(partition, OffsetSpec.latest()));
      Map<TopicPartition, OffsetAndMetadata> boundary = new HashMap<>();
      admin
          .listOffsets(latest)
          .all()
          .get()
          .forEach(
              (partition, offset) ->
                  boundary.put(partition, new OffsetAndMetadata(offset.offset())));
      try {
        admin.alterConsumerGroupOffsets(group, boundary).all().get();
      } catch (ExecutionException failure) {
        if (!(failure.getCause() instanceof GroupIdNotFoundException)) {
          throw failure;
        }
        // Un grupo que aún no existe no admite la alteración por Admin: el mismo commit simple lo
        // crea.
        commitBoundary(bootstrapServers, group, boundary);
      }
    } catch (ExecutionException failure) {
      throw new IllegalStateException("No pude fijar la frontera de " + group, failure);
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException("Interrumpido al fijar la frontera de " + group, interrupted);
    }
  }

  static long members(String bootstrapServers, String group) {
    try (Admin admin = Admin.create(Map.of("bootstrap.servers", bootstrapServers))) {
      return group(admin, group).map(description -> description.members().size()).orElse(0);
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException("Interrumpido al consultar " + group, interrupted);
    } catch (ExecutionException failure) {
      throw new IllegalStateException("No pude consultar los miembros de " + group, failure);
    }
  }

  static int assignedPartitions(String bootstrapServers, String group)
      throws ExecutionException, InterruptedException {
    try (Admin admin = Admin.create(Map.of("bootstrap.servers", bootstrapServers))) {
      return group(admin, group).stream()
          .flatMap(description -> description.members().stream())
          .mapToInt(member -> member.assignment().topicPartitions().size())
          .sum();
    }
  }

  private static List<TopicPartition> partitions(Admin admin, String topic)
      throws ExecutionException, InterruptedException {
    return admin
        .describeTopics(List.of(topic))
        .allTopicNames()
        .get()
        .get(topic)
        .partitions()
        .stream()
        .map(partition -> new TopicPartition(topic, partition.partition()))
        .toList();
  }

  private static void commitBoundary(
      String bootstrapServers, String group, Map<TopicPartition, OffsetAndMetadata> boundary) {
    Properties properties = new Properties();
    properties.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrapServers);
    properties.put(ConsumerConfig.GROUP_ID_CONFIG, group);
    properties.put(ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, "false");
    properties.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class);
    properties.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class);
    try (KafkaConsumer<String, String> consumer = new KafkaConsumer<>(properties)) {
      consumer.assign(List.copyOf(boundary.keySet()));
      consumer.commitSync(boundary);
    }
  }

  private static Optional<ConsumerGroupDescription> group(Admin admin, String group)
      throws ExecutionException, InterruptedException {
    try {
      return Optional.of(admin.describeConsumerGroups(List.of(group)).all().get().get(group));
    } catch (ExecutionException failure) {
      if (failure.getCause() instanceof GroupIdNotFoundException) {
        return Optional.empty();
      }
      throw failure;
    }
  }

  private static DriverManagerDataSource adminSource(Connections connections) {
    DriverManagerDataSource source = new DriverManagerDataSource();
    source.setDriverClassName("org.postgresql.Driver");
    source.setUrl(connections.database().adminUrl());
    source.setUsername(connections.database().adminUser());
    source.setPassword(connections.database().adminPassword());
    return source;
  }
}

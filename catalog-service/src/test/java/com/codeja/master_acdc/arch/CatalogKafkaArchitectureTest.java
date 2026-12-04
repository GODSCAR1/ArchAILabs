package com.codeja.master_acdc.arch;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;

/**
 * Lab S24 (docs/events.md): consumir eventos de Pedidos es un adaptador de entrada. Solo el
 * adaptador de mensajería declara listeners de Kafka y el núcleo de catalog no sabe de Kafka.
 */
@AnalyzeClasses(
    packages = "com.codeja.master_acdc",
    importOptions = ImportOption.DoNotIncludeTests.class)
class CatalogKafkaArchitectureTest {

  @ArchTest
  static final ArchRule kafka_listeners_only_in_inbound_messaging_adapters =
      noClasses()
          .that()
          .resideOutsideOfPackage("..catalog.infrastructure.adapters.in.messaging..")
          .should()
          .dependOnClassesThat()
          .haveFullyQualifiedName("org.springframework.kafka.annotation.KafkaListener")
          .because("lab S24: un listener de Kafka es un adaptador de entrada de mensajería");

  @ArchTest
  static final ArchRule catalog_core_does_not_depend_on_kafka =
      noClasses()
          .that()
          .resideInAnyPackage("..catalog.domain..", "..catalog.application..")
          .should()
          .dependOnClassesThat()
          .resideInAnyPackage("org.apache.kafka..", "org.springframework.kafka..")
          .because("ADR 0012: el núcleo no depende de frameworks ni del transporte de eventos");
}

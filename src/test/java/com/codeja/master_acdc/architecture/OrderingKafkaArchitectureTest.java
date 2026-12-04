package com.codeja.master_acdc.architecture;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;

/**
 * Lab S24 (docs/events.md): el envío a Kafka es un adaptador de salida. Solo el adaptador de
 * mensajería conoce KafkaTemplate; config le pasa un ProducerFactory y el núcleo no sabe de Kafka.
 * Paso 9: un listener de Kafka es un adaptador de entrada de mensajería.
 */
@AnalyzeClasses(
    packages = "com.codeja.master_acdc",
    importOptions = ImportOption.DoNotIncludeTests.class)
class OrderingKafkaArchitectureTest {

  @ArchTest
  static final ArchRule kafka_template_only_in_outbound_messaging_adapters =
      noClasses()
          .that()
          .resideOutsideOfPackage("..infrastructure.adapters.out.messaging..")
          .should()
          .dependOnClassesThat()
          .haveFullyQualifiedName("org.springframework.kafka.core.KafkaTemplate")
          .because(
              "lab S24: publicar en Kafka es responsabilidad del adaptador de salida de mensajería;"
                  + " config le pasa un ProducerFactory");

  @ArchTest
  static final ArchRule kafka_listeners_only_in_inbound_messaging_adapters =
      noClasses()
          .that()
          .resideOutsideOfPackage("..infrastructure.adapters.in.messaging..")
          .should()
          .dependOnClassesThat()
          .haveFullyQualifiedName("org.springframework.kafka.annotation.KafkaListener")
          .because("lab S24 paso 9: un listener de Kafka es un adaptador de entrada de mensajería");

  @ArchTest
  static final ArchRule core_does_not_depend_on_kafka =
      noClasses()
          .that()
          .resideInAnyPackage("..domain..", "..application..")
          .should()
          .dependOnClassesThat()
          .resideInAnyPackage("org.apache.kafka..", "org.springframework.kafka..")
          .because("ADR 0012: el núcleo no depende de frameworks ni del transporte de eventos");
}

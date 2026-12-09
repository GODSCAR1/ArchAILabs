package com.codeja.master_acdc.architecture;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

import com.tngtech.archunit.base.DescribedPredicate;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;

/**
 * Protecciones del checkout orquestado (lab S22, paso 10; ADR 0021 y 0022). El dominio de la SAGA
 * es Java puro y ninguna transacción espera a otro servicio por HTTP: el estado y sus comandos se
 * confirman juntos y los efectos remotos viajan por el outbox.
 */
@AnalyzeClasses(
    packages = "com.codeja.master_acdc",
    importOptions = ImportOption.DoNotIncludeTests.class)
class CheckoutArchitectureTest {

  static final String CHECKOUT_DOMAIN = "com.codeja.master_acdc.ordering.domain.checkout..";

  static final String SPRING_TRANSACTIONAL =
      "org.springframework.transaction.annotation.Transactional";
  static final String JAKARTA_TRANSACTIONAL = "jakarta.transaction.Transactional";
  static final String TRANSACTION_TEMPLATE =
      "org.springframework.transaction.support.TransactionTemplate";
  static final String CONFIGURATION = "org.springframework.context.annotation.Configuration";

  /**
   * Código que abre o declara transacciones: anotado con @Transactional (en la clase o en un
   * método) o que usa TransactionTemplate. Las clases @Configuration quedan fuera: ensamblan beans,
   * no ejecutan la transacción.
   */
  static final DescribedPredicate<JavaClass> TRANSACTIONAL_CODE =
      DescribedPredicate.describe(
          "abren transacciones (@Transactional o TransactionTemplate fuera de @Configuration)",
          type ->
              isTransactional(type)
                  || (!type.isAnnotatedWith(CONFIGURATION) && usesTransactionTemplate(type)));

  @ArchTest
  static final ArchRule checkout_domain_has_no_spring_or_kafka =
      noClasses()
          .that()
          .resideInAPackage(CHECKOUT_DOMAIN)
          .should()
          .dependOnClassesThat()
          .resideInAnyPackage(
              "org.springframework..",
              "org.apache.kafka..",
              "jakarta..",
              "java.sql..",
              "javax.sql..")
          .because(
              "el coordinador de la SAGA es dominio puro (ADR 0021): decide transiciones y"
                  + " comandos; persistirlos, publicarlos y abrir transacciones es trabajo de los"
                  + " adaptadores");

  @ArchTest
  static final ArchRule transactional_code_does_not_call_other_services_over_http =
      noClasses()
          .that(TRANSACTIONAL_CODE)
          .should()
          .dependOnClassesThat()
          .resideInAnyPackage(HexagonalArchitectureTest.HTTP_CLIENTS)
          .because(
              "una transacción no espera a otro servicio (ADR 0021): lo remoto se resuelve antes de"
                  + " abrirla, como los precios al crear el pedido, o viaja después por el outbox");

  private static boolean usesTransactionTemplate(JavaClass type) {
    return type.getDirectDependenciesFromSelf().stream()
        .anyMatch(dependency -> TRANSACTION_TEMPLATE.equals(dependency.getTargetClass().getName()));
  }

  private static boolean isTransactional(JavaClass type) {
    return type.isAnnotatedWith(SPRING_TRANSACTIONAL)
        || type.isAnnotatedWith(JAKARTA_TRANSACTIONAL)
        || type.getMethods().stream()
            .anyMatch(
                method ->
                    method.isAnnotatedWith(SPRING_TRANSACTIONAL)
                        || method.isAnnotatedWith(JAKARTA_TRANSACTIONAL));
  }
}

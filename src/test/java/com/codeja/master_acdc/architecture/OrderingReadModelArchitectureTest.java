package com.codeja.master_acdc.architecture;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

import com.tngtech.archunit.base.DescribedPredicate;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;
import java.util.Set;

@AnalyzeClasses(
    packages = "com.codeja.master_acdc",
    importOptions = ImportOption.DoNotIncludeTests.class)
class OrderingReadModelArchitectureTest {
  private static final String ORDERING = "com.codeja.master_acdc.ordering.";
  private static final Set<String> VALUES =
      Set.of(
          ORDERING + "domain.model.OrderStatus", ORDERING + "domain.model.OrderReadScope",
          ORDERING + "domain.model.OrderListingCriteria", ORDERING + "domain.model.OrderSummary");

  @ArchTest
  static final ArchRule read_models_only_use_catalogued_domain_values =
      noClasses()
          .that()
          .resideInAPackage("..ordering.infrastructure.adapters.out.readmodel..")
          .should()
          .dependOnClassesThat(
              new DescribedPredicate<>("uncatalogued domain types") {
                @Override
                public boolean test(JavaClass type) {
                  return type.getPackageName().contains(".domain.")
                      && !VALUES.contains(type.getName())
                      && !type.getName().startsWith(ORDERING + "domain.model.OrderReadScope$");
                }
              })
          .because("ADR 0018: las vistas no cargan agregados, eventos ni puertos de escritura");

  @ArchTest
  static final ArchRule read_models_do_not_call_http =
      noClasses()
          .that()
          .resideInAPackage("..ordering.infrastructure.adapters.out.readmodel..")
          .should()
          .dependOnClassesThat()
          .resideInAnyPackage(
              "java.net..",
              "org.springframework.web.client..",
              "org.springframework.web.service..",
              "org.springframework.http.client..",
              "feign..")
          .because("los GET se reproducen desde snapshots, no desde Catálogo");

  @ArchTest
  static final ArchRule application_does_not_depend_on_read_model_implementations =
      noClasses()
          .that()
          .resideInAPackage("..ordering.application..")
          .should()
          .dependOnClassesThat()
          .resideInAPackage("..infrastructure.adapters.out.readmodel..");

  @ArchTest
  static final ArchRule query_controller_does_not_depend_on_commands =
      noClasses()
          .that()
          .haveSimpleName("OrderQueryController")
          .should()
          .dependOnClassesThat(
              new DescribedPredicate<>("command ports or aggregates") {
                @Override
                public boolean test(JavaClass type) {
                  return (ORDERING + "domain.model.Order").equals(type.getName())
                      || ((ORDERING + "application.port").equals(type.getPackageName())
                          && Set.of(
                                  "CreateOrderUseCase",
                                  "CancelOrderUseCase",
                                  "ConfirmOrderUseCase",
                                  "RefundOrderUseCase",
                                  "PlacePreparedOrderUseCase",
                                  "OrderPaymentPhasesUseCase")
                              .contains(type.getSimpleName()));
                }
              })
          .because("ADR 0018: el controlador de consultas no ejecuta comandos");
}

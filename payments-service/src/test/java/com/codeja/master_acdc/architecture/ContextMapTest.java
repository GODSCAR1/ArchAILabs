package com.codeja.master_acdc.architecture;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;

@AnalyzeClasses(
    packages = "com.codeja.master_acdc",
    importOptions = ImportOption.DoNotIncludeTests.class)
class ContextMapTest {
  @ArchTest
  static final ArchRule payments_depends_on_no_other_context =
      noClasses()
          .that()
          .resideInAPackage("..payments..")
          .should()
          .dependOnClassesThat()
          .resideInAnyPackage(
              "..ordering..",
              "..catalog..",
              "..inventory..",
              "..pricing..",
              "..identity..",
              "..exports..")
          .because("payments es un servicio independiente de los demás contextos (ADR 0017)");
}

package com.codeja.master_acdc.arch;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import org.junit.jupiter.api.Test;

class GatewayArchitectureTest {
  @Test
  void should_avoid_business_dependencies_when_importing_gateway() {
    var production =
        new ClassFileImporter()
            .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
            .importPackages("com.codeja.master_acdc");
    classes().should().resideInAPackage("com.codeja.master_acdc.gateway..").check(production);
    noClasses()
        .should()
        .dependOnClassesThat()
        .resideInAnyPackage(
            "..domain..",
            "com.codeja.master_acdc.catalog..",
            "com.codeja.master_acdc.ordering..",
            "com.codeja.master_acdc.identity..",
            "com.codeja.master_acdc.inventory..",
            "com.codeja.master_acdc.payments..",
            "com.codeja.master_acdc.pricing..")
        .check(production);
    classes().should().resideOutsideOfPackage("..domain..").check(production);
  }
}

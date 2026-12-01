package com.codeja.master_acdc.arch;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;

@AnalyzeClasses(
    packages = "com.codeja.master_acdc",
    importOptions = ImportOption.DoNotIncludeTests.class)
class CatalogMongoArchitectureTest {
  @ArchTest
  static final ArchRule mongo_dependencies_stay_in_catalog_infrastructure =
      noClasses()
          .that()
          .resideOutsideOfPackage("com.codeja.master_acdc.catalog.infrastructure..")
          .should()
          .dependOnClassesThat()
          .resideInAnyPackage("org.springframework.data.mongodb..", "org.bson..");

  @ArchTest
  static final ArchRule checkout_modules_do_not_depend_on_cached_product_detail =
      noClasses()
          .that()
          .resideInAnyPackage(
              "com.codeja.master_acdc.ordering..", "com.codeja.master_acdc.inventory..")
          .should()
          .dependOnClassesThat()
          .resideInAPackage("com.codeja.master_acdc.catalog.infrastructure.adapters.out.cache..");

  @ArchTest
  static final ArchRule checkout_modules_do_not_depend_on_product_detail_use_case =
      noClasses()
          .that()
          .resideInAnyPackage(
              "com.codeja.master_acdc.ordering..", "com.codeja.master_acdc.inventory..")
          .should()
          .dependOnClassesThat()
          .areAssignableTo("com.codeja.master_acdc.catalog.application.port.ProductDetailUseCase");
}

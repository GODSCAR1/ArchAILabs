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
  static final String ROOT = "com.codeja.master_acdc.";
  static final String MAP = " (docs/domain/context-map.md)";

  private static String[] modules(String... names) {
    String[] packages = new String[names.length];
    for (int i = 0; i < names.length; i++) {
      packages[i] = ROOT + names[i] + "..";
    }
    return packages;
  }

  @ArchTest
  static final ArchRule catalog_depends_on_no_other_context =
      noClasses()
          .that()
          .resideInAPackage(ROOT + "catalog..")
          .should()
          .dependOnClassesThat()
          .resideInAnyPackage(modules("ordering", "inventory", "pricing", "identity", "exports"))
          .because(
              "Catálogo es upstream de Pedidos: si necesita algo de otro contexto, reacciona a un"
                  + " evento de ese contexto (ADR 0014)"
                  + MAP);
}

package com.codeja.master_acdc;

public final class CatalogManagerToken {
  private CatalogManagerToken() {}

  public static String issue() {
    return TestTokens.issue("CATALOG_MANAGER");
  }
}

# PERSONA — permiso de recuperación

## Role.java (zona protegida)

Destino: `src/main/java/com/codeja/master_acdc/identity/domain/model/Role.java`.
Dentro del Set de ADMIN, inmediatamente después de `"order:refund",`, insertar:

```java
          "order:retry-compensation",
```

No insertar en SUPPORT. Los conjuntos completos resultantes son:

| Rol | Permisos exactos |
|---|---|
| CUSTOMER | order:create, order:read-own, order:cancel-own, order:confirm-own |
| CATALOG_MANAGER | product:write, stock:reserve |
| SUPPORT | order:read-any, order:refund |
| ADMIN | product:write, stock:reserve, order:read-any, order:refund, order:retry-compensation, user:read, user:manage |

## Expectativas de tests (ediciones normales al implementar)

En `identity/domain/model/RoleTest.java`, añadir `"order:retry-compensation",` después de `"order:refund",` únicamente al esperado de ADMIN de permissionTable.

En `identity/infrastructure/adapters/out/security/RolesAndPermissionsConverterTest.java`, añadir la misma línea en los conjuntos esperados de `List.of("ADMIN")` y `List.of("ADMIN", "SUPPORT")`, sin tocar los demás.

Añadir a RoleTest el test completo siguiente:

```java
  @Test
  @DisplayName("Solo ADMIN incorpora permiso de relanzar compensación")
  void should_grant_retry_compensation_only_when_role_is_admin() {
    assertThat(Role.ADMIN.permissions()).contains("order:retry-compensation");
    assertThat(Role.SUPPORT.permissions())
        .containsExactlyInAnyOrder("order:read-any", "order:refund");
    assertThat(Role.CUSTOMER.permissions()).doesNotContain("order:retry-compensation");
    assertThat(Role.CATALOG_MANAGER.permissions()).doesNotContain("order:retry-compensation");
    assertThat(Role.ADMIN.permissions()).doesNotContainAnyElementsOf(Role.CUSTOMER.permissions());
  }
```

Añadir al test del conversor el caso multirrol desconocido y SUPPORT en el test existente de authorities: ya existe `List.of("SUPPORT", "UNKNOWN")`, cuyo esperado debe permanecer exactamente `ROLE_SUPPORT, order:read-any, order:refund`. Conservar su aserción de igualdad exacta.

El escenario «Solo ADMIN incorpora permiso de relanzar compensación» también exige ausencia de claims nuevos: conservar `AuthFlowIT` con los ocho claims exactos. No modificar JwtTokenAdapter/JwtDecoderFactory ni añadir permisos al token.

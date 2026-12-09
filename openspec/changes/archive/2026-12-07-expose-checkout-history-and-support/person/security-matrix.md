# PERSONA — ampliación exacta de la matriz

Aplicar solo tras revisar esta propuesta y disponer de los endpoints. No copiar ni sustituir SecurityMatrixIT completo: contiene una supresión aprobada que no se reproduce aquí. No tocar anotaciones de contexto, ni expectativas actuales.

## 1. SecurityMatrixIT.java

Destino: `src/test/java/com/codeja/master_acdc/identity/SecurityMatrixIT.java`.
Insertar los dos métodos siguientes inmediatamente antes de `private void exercise(Endpoint endpoint, ...)`. No requieren imports nuevos. Quedan 488 líneas antes del formato, sin añadir entradas al enum para no mezclar la fixture atascada con la cancelación legada.

```java
  @ParameterizedTest(name = "{0} × {1} × {2}")
  @MethodSource("checkoutOperationsMatrix")
  @DisplayName("Matriz de soporte y relanzamiento respeta autoridades")
  void should_enforce_checkout_operations_when_role_requests_valid_resource(
      String operation, String target, String role, int code) throws Exception {
    exerciseCheckoutOperation(operation, target, role, code);
  }

  @ParameterizedTest(name = "{0} × {1} × {2}")
  @MethodSource("deniedCheckoutOperationsMatrix")
  @DisplayName("Permisos de soporte ocultan existencia al no autorizado")
  void should_hide_checkout_existence_when_operation_permission_is_missing(
      String operation, String target, String role, int code) throws Exception {
    exerciseCheckoutOperation(operation, target, role, code);
  }
```

## 2. SecurityMatrixSupport.java

Destino: `src/test/java/com/codeja/master_acdc/identity/SecurityMatrixSupport.java`.
Insertar antes de `Snapshot snapshot()`:

```java
  static java.util.stream.Stream<org.junit.jupiter.params.provider.Arguments>
      checkoutOperationsMatrix() {
    return SecurityMatrixCheckoutOperations.matrix();
  }

  static java.util.stream.Stream<org.junit.jupiter.params.provider.Arguments>
      deniedCheckoutOperationsMatrix() {
    return SecurityMatrixCheckoutOperations.deniedMatrix();
  }

  void exerciseCheckoutOperation(String operation, String target, String role, int code)
      throws Exception {
    org.mockito.Mockito.doReturn(java.time.Instant.parse("2026-12-07T10:15:30Z"))
        .when(spiedClock).instant();
    org.mockito.Mockito.clearInvocations(spiedOrders, spiedCheckoutSagas);
    new SecurityMatrixCheckoutOperations(this, spiedClock)
        .exercise(operation, target, role, code);
    if (code == 401 || code == 403 || "READ".equals(operation)) {
      org.mockito.Mockito.verifyNoInteractions(spiedOrders, spiedCheckoutSagas);
    }
  }
```

No se cambia assertProblem ni se reutiliza su 409 de cancelación para errores nuevos.
El auxiliar verifica 401/403 literalmente y el resto de errores del comando se cubre en CheckoutSupportIT/RetryCheckoutCompensationIT.

## 3. Auxiliar completo

Copiar `person/SecurityMatrixCheckoutOperations.java.proposed` de este change a
`src/test/java/com/codeja/master_acdc/identity/SecurityMatrixCheckoutOperations.java`.
Es un auxiliar sin configuración ni supresiones; solo los dos métodos de SecurityMatrixIT son tests.
No añade contexto ni modifica la base IntegrationTest. Sus INSERT construyen fixtures, no son un mecanismo de recuperación de producción.

## 4. Expectativas literales

Por cada destino propio/ajeno:

| Operación | Anónimo | CUSTOMER | CATALOG_MANAGER | SUPPORT | ADMIN |
|---|---|---|---|---|---|
| READ | 401 | 403 | 403 | 200 | 200 |
| RETRY_REFUND | 401 | 403 | 403 | 403 | 202 |
| RETRY_RELEASE | 401 | 403 | 403 | 403 | 202 |

El grupo de denegación añade propio/ajeno/inexistente:

- READ con CUSTOMER, CATALOG_MANAGER y UNKNOWN → 403.
- RETRY_REFUND/RETRY_RELEASE con CUSTOMER, CATALOG_MANAGER, SUPPORT, CUSTOMER+SUPPORT y UNKNOWN → 403.
- 401 exige `application/problem+json`, status=401, type literal unauthorized y WWW-Authenticate Bearer.
- 403 exige el mismo formato, status=403 y type literal forbidden.
- Toda denegación conserva el snapshot completo, incluidos outbox, SAGA y comandos, y no usa repositorio de pedido ni SAGA.
- READ 200 comprueba identidad, estado e historia de la vista, incluso para otro propietario; conserva el snapshot.
- RETRY 202 comprueba Location, cuerpo vacío, exactamente dos eventos de progreso y un comando correcto, sin cambios en pedido/stock/cuentas u otras SAGAs.

Primero ejecutar SecurityMatrixIT en homelab, luego todos los IT de ordering e identity. El archivo propuesto aún no está compilado; no atribuirle cobertura hasta ejecutarlo.

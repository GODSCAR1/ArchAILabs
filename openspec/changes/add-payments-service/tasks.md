# Tasks

## 1. Punto de control: payments-service autónomo

- [x] 1.1 Crear aplicación y `AGENTS.md` con la frase y alcance requeridos; verificar arranque y límites con `HexagonalArchitectureTest` y `ConventionsTest`.
- [x] 1.2 Crear base común PostgreSQL/WireMock JWKS con lock `master-acdc-testcontainers.lock` y copiar las reglas de ArchUnit de catálogo, literales salvo las sin sujeto, incluyendo `PersistenceRulesTest`, solo en rutas autorizadas; verificar mediante los tests de arquitectura y arranque del servicio.
- [x] 1.3 Implementar dominio, caso de uso, migración Flyway con restricción única compuesta por sujeto del JWT y clave, y persistencia atómica en esquema `payments`; verificar con unitarios y un IT PostgreSQL que use `@DisplayName("Importe autorizado")`, `@DisplayName("Importe superior al máximo")`, `@DisplayName("Repetición idéntica")`, `@DisplayName("Conflicto de idempotencia")` y `@DisplayName("Misma clave de otro usuario")`, incluyendo repetición concurrente y persistencia tras reinicio.
- [x] 1.4 Implementar endpoint, validación de clave y cuerpo, y ProblemDetail de rechazo y conflicto; verificar con tests HTTP los escenarios de 1.3, más peticiones sin clave y cuerpos inválidos sin efectos.
- [x] 1.5 Configurar JWT/JWKS, issuer, audiencia, permisos y health; implementar `PaymentsSecurityMatrixIT` con `@DisplayName("Matriz de autorización de pagos")`, `@DisplayName("Token inválido o claves no disponibles")` y `@DisplayName("Health público")`; comprobar todos los roles, challenge y ausencia de efectos.
- [x] 1.6 Ejecutar cada IT añadido explícitamente con Failsafe y después `bash ./mvnw -B verify` desde `payments-service/`; no continuar hasta verde y documentar cualquier problema ambiental.

## 2. Punto de control: ordering con Feign y WireMock

- [x] 2.1 Sustituir `RestPaymentGateway` por `PaymentsFeignClient`, `ErrorDecoder` y `PaymentsAdapter` sin cambiar `PaymentGateway`; configurar ambos timeouts, ausencia de reintentos y JWT en interceptor. Verificar con tests contra el adaptador que ruta, clave, COP, importe y bearer se envían correctamente.
- [x] 2.2 Probar por filas con WireMock y a través del adaptador: 200 AUTHORIZED, 200 DECLINED, 402, 409, 5xx, conexión reiniciada y retraso superior al timeout; verificar respectivamente resultados y excepciones exigidas, sin reintentos; cubrir respuesta sin estado y comprobar que el log contiene estado HTTP y `type` controlado si existe, nunca cuerpo, `detail` ni cabeceras, con `PaymentResult` sin cambios.
- [x] 2.3 Actualizar `docs/architecture/workspace.dsl` con archivos justificativos y vistas existentes; verificar con validate de Structurizr. Comprobar que la fila 5 sigue vigente; si requiere cambio, proponer texto y detenerse.
- [x] 2.4 Ejecutar los tests WireMock del adaptador y los tests de caracterización de pedidos y seguridad afectados; ejecutar explícitamente cada IT añadido o cambiado con Failsafe y no continuar hasta verde.
- [x] 2.5 Anotar en `docs/lab-s23.md` la diferencia con «declined con el motivo»: el adaptador registra estado HTTP y `type` controlado si existe, nunca `detail`, cuerpo ni cabeceras, y devuelve el enum `DECLINED`; verificar por revisión del documento y con el test de registro de 2.2.

## 3. Punto de control: integración de raíz

- [x] 3.1 Ejecutar `bash ./verify-quality.sh --fast` con timeout mínimo de 600 s; corregir causas sin modificar protecciones y registrar el resultado.

## Workflow follow-up

- La persona revisa y cierra la ventana protegida y ejecuta `bash ./verify-quality.sh --full`.

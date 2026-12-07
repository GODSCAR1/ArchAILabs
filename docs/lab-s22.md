# Lab S22 — Checkout orquestado expuesto por HTTP

Change: `openspec/changes/expose-checkout-saga-api` (4b). Decisiones: ADR 0021, ADR 0013,
ADR 0014, ADR 0016 y ADR 0018. El enunciado original vive en `docs/lab-s22-enunciado.md`.

## Entrada HTTP del checkout

`POST /api/orders` prepara precios y nombres fuera de transacción, fija el importe con
`CatalogOrderAmountCalculator` (reglas de volumen actuales y COP), crea el pedido PENDING e inicia
`StartCheckout` en la misma transacción que el evento inicial, la SAGA y el primer comando durable.
Responde HTTP 202 con `Location: /api/orders/{id}`, el cuerpo PENDING existente y `ETag "1"`.
`sagaId` es el id del pedido y no se expone. No hay reserva ni autorización HTTP síncronas en la
creación.

Los precios son obligatorios antes de escribir: sin precio de una línea responde 422
`payment-price-unavailable`; 5xx o transporte responden 503 `catalog-unavailable` con
`Retry-After: 1`; otro 4xx responde 500 `catalog-call-failed`. Ninguno deja pedido, SAGA, comando
ni cambio de stock.

## Cancelación de compras orquestadas

| Pedido | Compra asociada | Resultado |
|---|---|---|
| PENDING | ninguna (legado) | 200, CANCELLED, evento y liberación síncrona una vez |
| PENDING | cualquier estado, también compensación o atasco | 409 `order-not-cancellable`, sin efectos |
| PAID | COMPLETED o legado sin SAGA | 409 `order-not-cancellable`, sin efectos |
| REJECTED | FAILED | 409 `order-not-cancellable`, sin efectos |
| PAYING, SHIPPED, CANCELLED, REFUNDED | cualquiera | 409 existente |
| Ajeno o inexistente | cualquiera | 404 antes de consultar la compra |
| Sin permiso | cualquiera | 403 antes de consultar la propiedad |

La decisión sale del modelo de escritura: `CancelOrderService` carga el pedido por propietario y
consulta `CheckoutSagaStore.loadByOrderId`. El agregado solo permite PENDING sin compra
(`Order.cancel(Instant, boolean checkoutStarted)`). El UPDATE de persistencia añade la misma
condición en SQL (`status = 'PENDING'`, propietario, versión y `NOT EXISTS checkout_saga`), de modo
que una lectura previa obsoleta tampoco permite cancelar.

Cancelar no avanza ni compensa la compra: no consume respuestas, no genera `ReleaseStock` ni
`RefundPayment`. Si la compra espera reserva, cobro o compensación, las respuestas posteriores
siguen su curso y pueden terminar PAID o REJECTED. Solo el PENDING legado sin SAGA conserva la
liberación síncrona de `InventoryFacade.release` (ADR 0016).

Cancelar con devolución queda fuera de alcance: H7 sigue abierto (Andrés, Marta y Jorge). H8
(carrito, cupones y tarifas) sigue abierto (Lucía y Jorge); este paso no decide esas políticas.

## Cobertura de pago del checkout

4a ya cubría el total de una compra, el contrato y routing de los comandos, la compensación por
rechazo y la alerta de compensación atascada (`CheckoutCompletedIT`, `CheckoutCommandOutboxIT`,
`CheckoutPaymentDeclinedIT`, `CheckoutCompensationLogIT`). Faltaban dos garantías del flujo HTTP:

- `CheckoutHttpPaymentContractIT` comprueba que la captura usa la clave `sagaId`, el importe fijado en
  COP y ningún JWT, email ni dato personal en el mensaje o sus cabeceras.
- El mismo IT envía un rechazo con campos privados adicionales y comprueba que la compensación
  termina REJECTED/FAILED sin que esos marcadores aparezcan en los logs.

## Verificación

Unitarios focalizados:

```bash
bash scripts/remote-run.sh './mvnw -B test -Dtest=CancelOrderServiceTest,OrderTest,OrderEventMapperTest'
```

IT focalizados (Kafka y PostgreSQL reales en el homelab):

```bash
bash scripts/remote-run.sh './mvnw -B verify -Dtest=NoUnitTests -Dsurefire.failIfNoSpecifiedTests=false -Dit.test=CheckoutCancellationIT,OrderCancellationIT,OrderRefundConcurrencyIT,OrderEventOutboxConcurrencyIT,OrderEventOutboxAtomicityIT,OrderPlacementIT,OrderPreparationTransactionBoundaryIT,CheckoutPaymentIT,CatalogCheckoutScenariosIT,CatalogOutageOrdersIT,CheckoutHttpPaymentContractIT -Dspotbugs.skip -Dpmd.skip'
```

Resultado focalizado (2026-12-06, homelab): 71 unitarios, 36 IT de cancelación y 41 IT de creación,
precios, catálogo y contrato de pago, sin fallos ni omisiones. La suite completa, las matrices de
seguridad y los contratos se ejecutan en 7.x. La retirada del endpoint de confirmación y del camino
síncrono es 4.x; hasta entonces las pruebas que aún dependen de ese camino siguen su curso.

## Resultados finales (2026-12-06, homelab)

### Suites y contratos

- 7.1, unitarios de ordering, inventory y ArchUnit:
  `./mvnw -B test -Dtest="com.codeja.master_acdc.ordering.**.*Test,com.codeja.master_acdc.inventory.**.*Test,com.codeja.master_acdc.architecture.**.*Test,com.codeja.master_acdc.arch.**.*Test" -Dsurefire.failIfNoSpecifiedTests=false`
  → **725 tests, 0 fallos, 0 omitidos**, incluido `OrderControllerTest` y las reglas de arquitectura.
- 7.2, todos los IT de ordering, identity e inventory más exportación, infraestructura y esquema:
  `./mvnw -B verify -Dtest=NoUnitTests -Dsurefire.failIfNoSpecifiedTests=false -Dit.test="com.codeja.master_acdc.ordering.**.*IT,com.codeja.master_acdc.identity.**.*IT,com.codeja.master_acdc.inventory.**.*IT,OpenApiExportIT,IntegrationTestInfrastructureIT,SchemaIT" -Dspotbugs.skip -Dpmd.skip`
  → **749 IT, 0 fallos, 0 omitidos** en 116 clases. `IntegrationTestInfrastructureIT` 4/4,
  `SchemaIT` 1/1, `OpenApiExportIT` 2/2; cobertura JaCoCo cumplida.
- Gateway: `./mvnw -f gateway/pom.xml -B verify` → 13 unitarios y 24 IT, 0 fallos.
  `GatewayProxyIT` 19/19, `GatewayCompressionNegotiationIT` 1/1, `GatewaySecurityMatrixIT` 4/4;
  Spotless, Checkstyle, SpotBugs, PMD y cobertura en verde.
- Pagos: `./mvnw -f payments-service/pom.xml -B verify` → 49 IT, 0 fallos, cobertura cumplida.
- Contratos: `api/openapi.yaml` es copia byte a byte de `target/openapi.yaml` (SHA-256
  `187cfdbfc20f5b78b6896dac0d85f38b4fc598d02aabdd22344dfc4e5f605ff5`). oasdiff `breaking`
  contra `origin/main` con `api/oasdiff-accepted.txt` → **0 errores** y 3 avisos de enum `REJECTED`;
  Spectral → 0 errores y 19 avisos preexistentes de descripción.
- `verify-quality.sh --fast` en verde: specs 34/34, archivados 37/37 y todos los escenarios con test.
  **No se ejecutó `--full`**: queda para PERSONA antes del PR (contratos, Structurizr, matrices y PIT).

### Compresión en el gateway

Spring Framework 7 activa la compresión del cliente JDK por defecto: el proxy añadía
`Accept-Encoding` aunque el cliente no lo pidiera y descomprimía la respuesta, dejando el ETag
`"1--gzip"` de la representación gzip en un cuerpo identity. `GatewayHttpClientConfiguration`
desactiva `enableCompression(false)`, de modo que el gateway reenvía `Accept-Encoding` y
`Content-Encoding` y no reescribe el ETag. `GatewayCompressionNegotiationIT` (no protegido) cubre
los dos casos: sin `Accept-Encoding` → cuerpo identity y ETag `"1"`; con `Accept-Encoding: gzip` →
`Content-Encoding: gzip`, cuerpo comprimido y ETag `"1--gzip"` coherentes. No se tocaron rutas,
seguridad, filtros ni `application.yaml`.

### operationId del reset de contraseña

Al retirar `POST /api/orders/{id}/confirmation` desaparece su `operationId: confirm`; springdoc
reasigna el identificador libre y `/api/auth/password-reset/confirm` pasa de `confirm_1` a
`confirm`. Es una consecuencia del generador, no una edición manual del contrato: `api/openapi.yaml`
se copió tal cual desde `target/openapi.yaml`. `api/oasdiff-accepted.txt` solo acepta la retirada de
la ruta y del 201; los avisos de `REJECTED` no son errores.

### Límites conocidos

Este paso no implementa ni declara recuperación automática tras reinicio ni timeouts de la SAGA;
siguen siendo limitaciones conocidas del change 5. El inventario de producción de ordering,
inventory y gateway no contiene callers de las clases retiradas, y `docs/architecture/workspace.dsl`
no nombra componentes retirados. La ventana de zona protegida está cerrada; no se añadieron
supresiones ni se editaron reglas, umbrales o baselines.

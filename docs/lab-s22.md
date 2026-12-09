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

## Timeouts de la SAGA (change 5)

Los cuatro plazos ya se persisten por compra y `CheckoutSaga.on(CheckoutTimeout, Instant)` ya
decide la compensación. Este change conecta esas decisiones a un disparador durable. La cadencia
del disparador es independiente de los plazos:

| Propiedad | Producción | Perfil test |
|---|---|---|
| `shop.checkout.timeout-job.initial-delay` | `PT10S` | `PT1H` |
| `shop.checkout.timeout-job.poll-delay` | `PT1S` | `PT1H` |
| `shop.checkout.reservation-timeout` | `PT10S` | sin cambio |
| `shop.checkout.payment-timeout` | `PT30S` | sin cambio |
| `shop.checkout.refund-timeout` | `PT30S` | sin cambio |
| `shop.checkout.release-timeout` | `PT10S` | sin cambio |

En los IT el job no se dispara solo: se adelanta `spiedClock` hasta el `deadline` persistido y se
invoca `runOnce()` directamente. Ningún test cambia plazos por SQL ni los acorta.

### Circuito y atomicidad

Cada pasada ejecuta `findOverdue()` (hasta 50 identificadores `deadline <= now`, orden
`deadline, id`) y llama a `handle(sagaId)` una vez por candidata. `handle` toma un único instante y
dentro de su propia transacción (`REQUIRES_NEW`): reclama la fila con
`SELECT … FOR UPDATE SKIP LOCKED`, restaura el agregado, aplica `on(CheckoutTimeout)`, guarda con
CAS de versión y entrega los comandos a `CheckoutCommandProcessor`. El lock sigue vivo hasta el
commit, que cubre a la vez progreso, efectos locales del pedido y comandos durables en
`checkout_command_outbox`.

- Una transacción por compra: el fallo de una revierte solo su versión, plazo, contador, pedido y
  outbox; las demás candidatas de la pasada siguen.
- Kafka nunca se envía desde esa transacción: el relay publica después, como en el resto del
  checkout.
- Sin efecto si la candidata ya no vence o no existe: no hay `save` ni comandos.
- Un fallo de almacenamiento no consume reintentos de compensación: la fila conserva su plazo y
  vuelve a ser candidata en otra pasada (`CheckoutTimeoutAtomicityIT`).

### Decisiones aplicadas al vencer

| Estado al vencer | Transición / motivo | Comando | Espera siguiente |
|---|---|---|---|
| RESERVING_STOCK | RELEASING_STOCK / INVENTORY_TIMEOUT | ReleaseStock | release-timeout, inicial PT10S |
| CAPTURING_PAYMENT | REFUNDING_PAYMENT / PAYMENT_TIMEOUT | RefundPayment | refund-timeout, inicial PT30S |
| REFUNDING_PAYMENT con retries < 3 | Mismo estado y motivo; retries + 1 | RefundPayment | refund-timeout desde now |
| RELEASING_STOCK con retries < 3 | Mismo estado y motivo; retries + 1 | ReleaseStock | release-timeout desde now |
| Cualquier compensación con retries = 3 | COMPENSATION_STUCK; conserva motivo y paso, sin deadline | AlertCompensationStuck | Sin retry automático |
| COMPLETED, FAILED, COMPENSATION_STUCK sin deadline | Sin transición | Ninguno | Ninguna |

`PaymentRefunded` inicia la liberación con presupuesto nuevo; `StockReleased` confirma FAILED y
rechaza con el motivo conservado. El pedido sigue PENDING durante toda la compensación y el atasco;
el stock sigue retenido hasta que la liberación se confirma. El atasco no es terminal: la respuesta
tardía del paso atascado permite continuar, y la alerta ERROR se registra después del commit
(`CheckoutCompensationLogAdapter`, sin datos personales). `RetryCompensation` (relanzamiento
administrativo) no lo invoca el job.

### Concurrencia, carreras y límites

- Dos jobs pueden leer el mismo lote; solo uno reclama cada fila. El otro la salta
  (`SKIP LOCKED`) y sigue con las demás.
- Respuesta antes de reclamar: se reevalúa el plazo vigente y no hay efecto si ya no vence.
- Timeout antes que una respuesta que cargó la versión anterior: la respuesta pierde el CAS como
  conflicto transitorio, Kafka la reentrega y sus guards deciden sin confirmar ni duplicar efectos;
  no va al DLT (`CheckoutTimeoutReplyRaceIT`).
- Lote de 50: acota memoria y trabajo por tick sin retener 50 locks; el resto se atiende en ticks
  posteriores. No se promete equidad global ni latencia acotada bajo saturación; si el lote entero
  permanece bloqueado o fallido se requiere diagnóstico operativo, no elevar el contador de
  negocio.
- `PT1S` es cadencia, no fecha límite de ejecución: todo `deadline <= now` se procesa, y un retraso
  solo pospone compensaciones.

Estas garantías se comprueban en `CheckoutTimeoutJobIT` (frontera y estados sin plazo) y
`CheckoutTimeoutConcurrencyIT` (solape y fallo aislado). El scheduler es detalle interno de Pedidos:
no añade contenedor, componente ni relación C4.

### Verificación

Unitarios focalizados (48, sin Spring):

```bash
bash scripts/remote-run.sh './mvnw -B test -Dtest=HandleCheckoutTimeoutServiceTest,CheckoutTimeoutJobTest,CheckoutTimeoutConfigurationTest,StartCheckoutServiceTest -Dsurefire.failIfNoSpecifiedTests=false'
```

IT focalizados de persistencia, atomicidad, job, concurrencia, carreras y compensaciones
(44 IT, PostgreSQL y Kafka reales):

```bash
bash scripts/remote-run.sh './mvnw -B verify -Dtest=NoUnitTests -Dsurefire.failIfNoSpecifiedTests=false -Dit.test=CheckoutOverdueSagasIT,CheckoutTimeoutAtomicityIT,CheckoutTimeoutJobIT,CheckoutTimeoutConcurrencyIT,CheckoutTimeoutReplyRaceIT,CheckoutTimeoutIT,CheckoutTimeoutCompensationIT,CheckoutSagaStoreIT,CheckoutAtomicityIT,CheckoutReplyConcurrencyIT,CheckoutCompensationLogIT -Dspotbugs.skip -Dpmd.skip'
```

Resultado (2026-12-06, homelab): 44 IT en 11 clases, 0 fallos. La regresión de store, mapper y
consumidores (`CheckoutSagaStoreIT`, `CheckoutAtomicityIT`, `CheckoutReplyConcurrencyIT`,
`CheckoutCompensationLogIT`) conserva snapshot, CAS e idempotencia sin tocar contratos anteriores.
Después se ejecutaron todos los IT de ordering e identity (675, 0 fallos) y, en Pagos, los dos IT
reutilizados (13, 0 fallos): `PaymentCheckoutSilentIT` y `PaymentCheckoutCompensationIT`, sin
código ni spec nuevos.

La recuperación tras interrupción del consumo se cubre ahora en el change 6a (sección
«Reinicio del orquestador»). La entrada administrativa para relanzar COMPENSATION_STUCK y las
vistas de soporte e historial siguen fuera del change 5 y pertenecen al change 6b.

`verify-quality.sh --fast` en verde (specs 44/44 y trazabilidad completa, capa 1, unitarios y
`SchemaIT`). El `--full` lo ejecuta PERSONA antes del PR.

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

El change 6a añade la aceptación automática de recuperación al reiniciar los listeners; el
reinicio real del contenedor sigue pendiente de evidencia manual de PERSONA (sección siguiente).
Los timeouts de la SAGA ya se disparan (sección «Timeouts de la SAGA»). El inventario de producción
de ordering, inventory y gateway no contiene callers de las clases retiradas, y
`docs/architecture/workspace.dsl` no nombra
componentes retirados. La ventana de zona protegida está cerrada; no se añadieron supresiones ni se
editaron reglas, umbrales o baselines.

## Reinicio del orquestador (change 6a)

Change: `verify-checkout-orchestrator-restart`, ADR 0021, paso 7 del enunciado.

`CheckoutOrchestratorRestartIT` hereda el único contexto común por `CheckoutHttpSupport` y
`CheckoutSupport`; reutiliza `CheckoutKafka`. Su escenario es
**«Reinicio de listeners completa la compra con una única solicitud de captura»**:

1. `POST /api/orders` devuelve 202, PENDING, Location y ETag `"1"`.
2. Inventario reserva dos unidades de diez y la SAGA llega a CAPTURING_PAYMENT; la captura
   durable está publicada con eventId, sagaId e importe 200.00 COP.
3. `KafkaListenerEndpointRegistry.stop()` detiene los consumidores de la raíz. Se publica
   `PaymentCaptured` contractual con ACK; mientras están detenidos, el pedido sigue PENDING.
4. Un `finally` los arranca incluso si falla el cuerpo de la interrupción; se espera también
   recuperar sus asignaciones, no solo `isRunning`.
5. Tras consumir, quedan COMPLETED/PAID, una única captura durable con la identidad original,
   una sola confirmación y stock 8. No hay compensación ni segunda reserva.

El otro método del IT provoca un `AssertionError` esperado dentro de la interrupción y comprueba
la recuperación de listeners/asignaciones. Nunca se espera el lag con los consumidores parados.

**Límite de la prueba:** reinicia consumidores, no la JVM; Pagos se simula solo en la frontera
Kafka y no hay movimiento monetario en este IT. Una captura durable no equivale a entrega
exactly-once: el relay puede reenviar el mismo mensaje.

La garantía de cobro único se compone con `payments-checkout`:
`PaymentCheckoutCaptureIT` («Captura duplicada conserva un solo cobro») verifica deduplicación
por sagaId; `PaymentCheckoutRestartIT` («Reinicio conserva la idempotencia y la compensación»)
reinicia un proceso de Pagos y conserva un CAPTURE y un REFUND, con neto cero. Este último no
prueba una compra COMPLETED. La pasarela de payments-service sigue siendo simulada, no bancaria.
La prueba manual siguiente aporta evidencia integrada de reinicio de Pedidos; no es un escenario
OpenSpec adicional ni modifica `spec-trace`.

### Drill manual aislado — solo PERSONA en el homelab

**Pendiente de ejecución por PERSONA.** Antes, PERSONA debe crear
`scripts/verify-checkout-restart.py` desde el bloque exacto de la tarea 2.1 y ejecutar su
`--self-test` (tarea 2.2). El agente no crea ni ejecuta ese script.

El script deriva `compose.yaml` con `docker compose config --format json`; registra la versión de
Compose y aborta si esa operación no está soportada. No usa el compose base para las mutaciones:
quita `container_name`, puertos y nombres globales de volúmenes/redes, rechaza recursos externos
y binds escribibles y comprueba etiquetas antes de mutar. El proyecto es exclusivamente
`acdc-s22-restart`; gateway publica un puerto dinámico en `127.0.0.1`.
No usar `compose.local.yaml`, `prune`, `down -v` ni comandos contra los contenedores previos
`acdc-*` o `pihole`. Si el aislamiento no funciona, detenerse y consultar; no reutilizar el stack.

PERSONA ya corrigió `compose.yaml`: Pagos tiene bootstrap Kafka y dependencia saludable. El
derivado los hereda, sin inyectarlos. Solo el derivado de ordering usa
`shop.checkout.payment-timeout=PT5M`, conservando el job de timeouts activo. El drill debe acabar
antes del plazo; no prueba la ventana productiva de 30 s ni cambia deadlines de compras existentes.

#### Preparación

Construir los JAR en la misma copia remota que se usará para el drill (los Dockerfiles no compilan).
Desde el PC, estos comandos delegan al homelab; ejecutarlos uno tras otro:

```bash
bash scripts/remote-run.sh './mvnw -B package'
bash scripts/remote-run.sh './mvnw -f catalog-service/pom.xml -B package'
bash scripts/remote-run.sh './mvnw -f payments-service/pom.xml -B package'
bash scripts/remote-run.sh './mvnw -f gateway/pom.xml -B package'
```

El resto se ejecuta **manualmente en el homelab**, desde esa copia del repo. Proporcionar por
entorno `POSTGRES_PASSWORD`, `ORDERING_DB_PASSWORD`, `PAYMENTS_DB_PASSWORD`,
`SHOP_JWT_PRIVATE_KEY` (ruta absoluta a PEM RSA de pruebas fuera del repo), `SHOP_OPS_USER` y
`SHOP_OPS_PASSWORD_HASH`. No leer `.env`, guardar valores en el repo ni usar trazas `set -x`.
La configuración interpolada pasa por stdin y no se imprime ni guarda.

```bash
python3 scripts/verify-checkout-restart.py --self-test
python3 scripts/verify-checkout-restart.py up
```

Anotar la versión Compose, el proyecto y el puerto loopback que muestra `up`. Para crear fixtures
sin imprimir contraseña, token ni cuerpos HTTP, abrir una sesión Python en **otra terminal**:

```bash
python3 -i scripts/verify-checkout-restart.py --self-test
```

Introducir estos bloques en la sesión Python (una línea vacía cierra la definición de función).
`Drill` selecciona solo el derivado; sus consultas usan el propietario del esquema en el Postgres
del drill. No introducir datos personales reales ni copiar JWT de otro stack.

```python
import secrets
from urllib.request import Request, urlopen

d = Drill()
binding = d.compose("port", "gateway", "8080")
base_url = "http://127.0.0.1:" + binding.rsplit(":", 1)[1]

def post(path, payload, expected, credential=None):
    headers = {"Content-Type": "application/json"}
    if credential is not None:
        headers["Authorization"] = "Bearer " + credential
    request = Request(base_url + path, json.dumps(payload).encode(), headers, method="POST")
    with urlopen(request, timeout=10) as response:
        assert response.status == expected
        return json.load(response), response.headers

email = "restart-" + secrets.token_hex(12) + "@example.invalid"
password = secrets.token_urlsafe(32) + "aA1!"
registered, _ = post("/api/auth/register",
                     {"email": email, "password": password, "name": "Cliente drill"}, 201)
account = str(UUID(registered["id"]))
changed = d.sql("""
UPDATE user_account SET roles = ARRAY['CUSTOMER', 'CATALOG_MANAGER']
WHERE id = :'saga'::uuid RETURNING id;
""", account)
assert changed.splitlines()[0] == account
login, _ = post("/api/auth/login", {"email": email, "password": password}, 200)
bearer = login["accessToken"]
created, _ = post("/api/products",
                  {"name": "Producto drill", "sku": "RESTART-" + secrets.token_hex(6),
                   "price": 100}, 201, bearer)
product = str(UUID(created["id"]))
inserted = d.sql("""
INSERT INTO stock (product_id, available, stock_version)
VALUES (:'saga'::uuid, 10, 1) RETURNING available;
""", product)
assert inserted.splitlines()[0] == "10"
```

La promoción de rol es **solo fixture operativa de PERSONA** sobre la cuenta recién registrada en
el drill, antes de su primer login. No añade un endpoint, no cambia `Role` ni relaja autorización.
El producto se crea por su API real; la fila de stock de prueba pertenece exclusivamente al
Postgres del proyecto aislado. Precio 100 × dos unidades = 200 COP, fuera de los modos iniciales
de rechazo/silencio por importes 20, 30 y 40.

#### Interrupción y recuperación

En la primera terminal, pausar Pagos **antes del POST** para que no gane la carrera:

```bash
python3 scripts/verify-checkout-restart.py arm
```

Volver a la sesión Python y crear la compra. No imprimir `login`, `bearer`, `password` ni cuerpos:

```python
order, headers = post("/api/orders",
                      {"lines": [{"productId": product, "quantity": 2}]}, 202, bearer)
saga = str(UUID(order["id"]))
assert order["status"] == "PENDING"
assert headers["Location"] == "/api/orders/" + saga
assert headers["ETag"] == '"1"'
print("sagaId=" + saga)
```

Inmediatamente, ejecutar en la primera terminal, sustituyendo solo el UUID:

```bash
python3 scripts/verify-checkout-restart.py run <sagaId>
```

`run` espera CAPTURING_PAYMENT **y captura publicada**, mata solo `ordering-service` con SIGKILL,
reanuda Pagos y espera un CAPTURE y respuesta publicada mientras Pedidos sigue detenido. Después
arranca Pedidos, espera COMPLETED/PAID, comprueba un único comando de captura y un CAPTURE, cero
REFUND, neto igual al importe y stock sin otro descuento. Su `finally` restaura los servicios.
Un timeout, compensación o recuento distinto es un fallo del drill, no evidencia de éxito.

En la sesión Python, confirmar el saldo y el importe de esta compra, sin incluir credenciales:

```python
assert d.sql(STOCK, saga).split("|")[-1] == "8"
assert d.sql("SELECT total, currency FROM checkout_saga WHERE id = :'saga'::uuid;", saga) == "200.00|COP"
print("stock_initial=10 quantity=2 stock_final=8 fixed_total=200.00 currency=COP")
del bearer, login, password
```

Si se interrumpe entre `arm` y `run`, o si hace falta recuperar el drill:

```bash
python3 scripts/verify-checkout-restart.py restore
```

Conservar evidencia antes de retirar **solo los contenedores/red del drill**, sin borrar volúmenes:

```bash
python3 scripts/verify-checkout-restart.py down
```

#### Evidencia manual

Ejecutado por PERSONA el 2026-12-07 en el homelab, sobre `lab/s22` en `2486266` más los dos scripts
del drill sin commitear (foto de remote-run `c7c1c5a2664e`), con docker compose 5.8.1 y proyecto
aislado `acdc-s22-restart`. Se lanzó de principio a fin con `scripts/checkout-restart-drill.py`,
que usa `verify-checkout-restart.py` y credenciales desechables propias en `~/.acdc-drill` (no lee
`~/.acdc-secrets` ni toca el stack `acdc-*`):

```bash
bash scripts/remote-run.sh './mvnw -B -q package -DskipTests && ./mvnw -f catalog-service/pom.xml -B -q package -DskipTests && ./mvnw -f payments-service/pom.xml -B -q package -DskipTests && ./mvnw -f gateway/pom.xml -B -q package -DskipTests'
bash scripts/remote-run.sh 'python3 scripts/checkout-restart-drill.py'
```

Salida real:

```text
self-test OK; no se ha invocado Docker
compose=5.8.1
project=acdc-s22-restart
gateway=127.0.0.1:32770
fixtures=ok product_price=100 stock_initial=10
payments_paused=true
sagaId=4f327f66-c228-42c5-a007-afaa708f5644 http=202 status=PENDING etag="1"
sagaId=4f327f66-c228-42c5-a007-afaa708f5644 before=CAPTURING_PAYMENT/PENDING capture_commands=1
ordering_stopped=true payment_reply_published=true captures=1 refunds=0
after=COMPLETED/PAID capture_commands=1 captures=1 refunds=0
net_matches_total=true stock_unchanged_after_restart=true
stock_initial=10 quantity=2 stock_final=8 fixed_total=200.00 COP
RESULTADO: simulacro de reinicio superado
down=ok (volúmenes del drill conservados)
```

Lectura: con Pedidos muerto por `SIGKILL` en CAPTURING_PAYMENT, Pagos cobró una vez y publicó su
respuesta; al arrancar Pedidos, el orquestador la consumió desde Kafka y la compra terminó
COMPLETED/PAID con un único comando de captura, un único movimiento CAPTURE, ninguna devolución,
neto igual al importe y el stock descontado una sola vez.

Incidencia del primer intento (saga `bf054448-…`): Pedidos no volvió a arrancar porque el script
usaba `docker compose start`, que espera a que todas las dependencias estén sanas y fallaba justo
después de reanudar Pagos. Arrancado a mano, esa compra también terminó. El script pasó a arrancar
el contenedor con `docker start` (etiqueta comprobada) y a esperar su healthcheck; los errores
operativos muestran ahora el verbo y las últimas líneas de error de Docker, sin la configuración.

### Verificación automática del change 6a

IT focalizados (2026-12-07, homelab): `CheckoutOrchestratorRestartIT`, `CheckoutCompletedIT`,
`CheckoutRepliesIT` y `CheckoutHttpPaymentContractIT`: **9 pruebas, 0 fallos, 0 errores y 0
omisiones**. Incluyen los dos métodos nuevos y las regresiones del contexto compartido.

```bash
bash scripts/remote-run.sh './mvnw -B verify -Dtest=NoUnitTests -Dsurefire.failIfNoSpecifiedTests=false -Dit.test=CheckoutOrchestratorRestartIT,CheckoutCompletedIT,CheckoutRepliesIT,CheckoutHttpPaymentContractIT -Dspotbugs.skip -Dpmd.skip'
```

Regresión completa de ordering/identity (2026-12-07, homelab): **677 IT, 0 fallos, 0 errores,
0 omisiones, cobertura cumplida**, incluido `OrderApiCharacterizationIT` y el IT nuevo. La primera
ejecución quedó incompleta por el límite de diez minutos del comando; se repitió sin límite y
terminó correctamente en 16 min 27 s.

```bash
bash scripts/remote-run.sh './mvnw -B verify -Dtest=NoUnitTests -Dsurefire.failIfNoSpecifiedTests=false -Dit.test="com.codeja.master_acdc.ordering.**.*IT,com.codeja.master_acdc.identity.**.*IT" -Dspotbugs.skip -Dpmd.skip'
```

Regresión de Pagos ejecutada después (2026-12-07, homelab): `PaymentCheckoutCaptureIT` (6) y
`PaymentCheckoutRestartIT` (1): **7 IT, 0 fallos, 0 errores y 0 omisiones**, sin modificar ese
servicio. La captura duplicada conserva un solo movimiento y el reinicio de Pagos conserva la
compensación con neto cero; no se atribuye COMPLETED al IT de Pagos. La ejecución focalizada
informa avisos de cobertura de otros paquetes de Pagos; no equivale a su gate completo de PR.

```bash
bash scripts/remote-run.sh './mvnw -f payments-service/pom.xml -B verify -Dtest=NoUnitTests -Dsurefire.failIfNoSpecifiedTests=false -Dit.test=PaymentCheckoutCaptureIT,PaymentCheckoutRestartIT -Dspotbugs.skip -Dpmd.skip'
```

Validación estricta del change y `spotless:check checkstyle:check`: correctos, cero violaciones.
`graphify update .` actualizó el grafo de código; avisó de extracción SQL incompleta por falta de
`tree_sitter_sql` y de archivos sin nodos, sin instalar dependencias ni hacer extracción semántica.

`verify-quality.sh --fast` ejecutado por el harness en verde: estado `passed`, exit code 0,
finalizado `2026-12-07T12:58:43.134Z` según `target/acdc/verify-status.json`; salida completa en
`target/acdc/verify.log`. Specs 33/33, archivados 45/45, trazabilidad, capas 1 y 2 y unitarios de
raíz/servicios correctos. No sustituye los IT anteriores ni el gate `--full`.

`--full`, creación del script, comprobación de Compose y drill siguen pendientes de PERSONA.
No se archiva ni sincroniza este change desde el agente.

## Historial de compra y soporte (change 6b)

El detalle del pedido proyecta el nuevo evento `OrderCheckoutProgressed` v1 junto a su historia.
Sobre esa misma vista se exponen dos operaciones: `GET /api/orders/{id}/support` (SUPPORT y
ADMIN) y `POST /api/orders/{id}/checkout/compensation-retry` (solo ADMIN, permiso
`order:retry-compensation`). El cliente solo gana `rejectionReason` en el detalle de un pedido
rechazado; no ve datos de la SAGA.

### Límites conocidos

- **Consistencia eventual.** El GET de soporte devuelve el último progreso proyectado, no el
  estado vivo de la SAGA. El POST decide exclusivamente con `checkout_saga`. El `Location` del
  202 apunta a la vista de soporte, pero no promete que esa vista ya refleje el relanzamiento.
  Una vista incompleta responde 503 `order-projection-pending` con `Retry-After: 1`, nunca un
  esqueleto con 200.
- **Historia anterior incompleta.** Los pedidos previos al productor no tienen pasos de compra y
  no se inventan: `saga: null` significa «sin información proyectada», no «no existe compra».
  Las entradas antiguas se devuelven como `legacy: true` con su estado y fecha originales. Un
  atasco anterior sin evento puede relanzarse por POST, y a partir de ahí se proyecta.
- **Crecimiento de la historia.** Cada paso de la SAGA añade una entrada al documento de
  detalle. Se mantiene el límite operativo previo (16 MB por documento en Mongo), sin recortar
  ni paginar. Si el volumen real lo exige, cambiar el modelo necesita una decisión humana.
- **Rollback del binario.** Los consumidores se desplegaron antes que el productor. Volver a un
  binario anterior deja el progreso congelado en la vista, pero no borra eventos.
- **Precisión decimal del sobre.** El consumidor genérico construía el `payload` como
  `JsonNode` con `double`, y `99999999999999999.99` llegaba como `1.0E17`. Se corrigió con un
  deserializador local del campo `payload` (`OrderEventPayloadDeserializer`), sin cambiar la
  configuración del consumidor. Las versiones del sobre se leen como enteros estrictos: no se
  truncan fracciones.

## Medición de los caminos de checkout (change measure-checkout-failure-paths)

Change: `measure-checkout-failure-paths`, paso 9. Tests de raíz que arrancan el JAR real de
payments-service como proceso hijo (`CheckoutPaymentsParticipant`) con la base dedicada
`payments_checkout_it` y el rol `payments_checkout_it_owner`, y leen su ledger
`payments.fake_gateway_operation` con ese mismo rol. Catálogo sigue simulado en la frontera HTTP del
contexto ya existente; la pasarela de Pagos es simulada, no bancaria.

Las conexiones de PostgreSQL y Kafka salen de los beans del contexto común; el proceso hijo recibe
solo host, puerto, credenciales de test y bootstrap por entorno. La JVM de Failsafe conserva un
único contexto de Spring: el participante no añade `@Import`, perfiles, mocks ni contenedores. La
base/rol y la frontera del grupo `payments-checkout` se recrean al abrir cada sesión; después del
primer POST no se mueven offsets. El log del hijo queda en `target/payments-checkout-it-*.log`. La
base y el rol son de test; el JAR y el observador comparten esa credencial, que no se imprime ni se
pasa por argv.

### Guarda del artefacto

El repackage de Spring Boot fija el mtime del JAR ejecutable en `1980-02-01` (build reproducible):
en el homelab, `payments-service-0.0.1-SNAPSHOT.jar` apareció con `1980-01-31 19:00 -0500` después
de un `clean package` real, cuyo instante quedó en `payments-service-0.0.1-SNAPSHOT.jar.original`.
Por eso la guarda exige ambos, legibles y con ruta real dentro de `payments-service/target`, y
compara el mtime del `.original` con `src/main` y el POM; falla antes del proceso si falta
cualquiera o si es anterior. `CheckoutPaymentsParticipantTest` cubre esos casos con archivos
temporales.

Empaquetado e IT en el mismo payload remoto:

```bash
bash scripts/remote-run.sh '(cd payments-service && bash ./mvnw -B clean package -DskipTests) && bash ./mvnw -B verify -Dtest=NoUnitTests -Dsurefire.failIfNoSpecifiedTests=false -Dit.test=CheckoutPaymentsParticipantIT,CheckoutFailurePathsIT -Dcheckout.failure.seed=2209 -Dspotbugs.skip -Dpmd.skip'
```

El empaquetado limpio tardó 14,0 s en el homelab; no se reutiliza un JAR anterior.

### Cinco caminos (observado)

Ejecución del 2026-12-07 en el homelab (`lab/s22`, foto `0a9e83410119`),
`CheckoutFailurePathsIT` método «Cinco caminos de checkout conservan los saldos medidos»:
**1 prueba, 0 fallos**, `participant_startup_ms=8419`. Precios de una unidad sin descuento; moneda
COP; pasarela simulada, no bancaria.

| Camino | Stock inicial→final | Importe fijado | SAGA | Pedido | CAPTURE | REFUND | Neto |
|---|---|---:|---|---|---:|---:|---:|
| Compra completada | 10→9 | 100.00 | COMPLETED | PAID | 100.00 | 0.00 | 100.00 |
| Stock insuficiente | 0→0 | 100.00 | FAILED | REJECTED | 0.00 | 0.00 | 0.00 |
| Pago rechazado | 10→10 | 20.00 | FAILED | REJECTED | 0.00 | 0.00 | 0.00 |
| Timeout de Inventario | 10→10 | 100.00 | FAILED | REJECTED | 0.00 | 0.00 | 0.00 |
| Timeout de Pagos que sí cobró | 10→10 | 40.00 | FAILED | REJECTED | 40.00 | 40.00 | 0.00 |

Sagas medidas: `67ad8951-3cc2-47f5-bbcf-ccaee0469b00` (COMPLETED),
`752f376d-0f29-42ba-9702-e7be85d34d3e` (INSUFFICIENT_STOCK),
`63908e7d-afba-4773-b68b-5967c0b1aa71` (PAYMENT_DECLINED),
`2b58a5bc-5fdb-4d22-a9f2-62efe2f55b13` (INVENTORY_TIMEOUT) y
`e97733b2-a2a7-4014-b333-e2b1ce2d7fe3` (PAYMENT_TIMEOUT). En Inventario se observó la reserva real
y la respuesta retenida antes de vencer; en Pagos, el CAPTURE de 40.00 sin respuesta y después el
REFUND. Los cinco terminaron tras drenar outboxes y grupos.

### Cien compras (observado)

Ejecución del 2026-12-07 en el homelab (foto `68bb5f10a742`), semilla por defecto **2209**
(`-Dcheckout.failure.seed=2209`): **1 prueba, 0 fallos**. Distribución
`{COMPLETED=20, INSUFFICIENT_STOCK=20, PAYMENT_DECLINED=20, INVENTORY_TIMEOUT=20, PAYMENT_TIMEOUT=20}`;
cien terminales, ninguna COMPENSATION_STUCK. Observado: CAPTURE 2800.00, REFUND 800.00, neto
2000.00 COP; stock agregado final 280 (100+100+100+0 menos las 20 unidades completadas); pasarela
simulada, no bancaria.

| Duración observada | Valor |
|---|---:|
| Arranque del participante | 8.176 ms |
| Cien compras | 123.018 ms |
| Arranque + cien compras | 131.223 ms |

Repetición con `-Dcheckout.failure.seed=2210` (foto `8428d0fbe459`): misma distribución y saldos,
arranque 8.087 ms, cien compras 121.871 ms, total 130.003 ms. La semilla se registra antes del
primer POST y solo cambia el orden de las compras.

Infraestructura: contenedores reutilizados del worktree y contexto de tests ya levantado; no es un
arranque en frío del stack. Valores por debajo de la estimación (20–60 s de arranque y 3–8 min de
lote); el empaquetado limpio va aparte (14,0 s medidos). Comando de repetición: el anterior,
cambiando `-Dcheckout.failure.seed`.

### Reinicio a mitad

Sin medición nueva: se cita la evidencia manual del change 6a («Reinicio del orquestador»,
2026-12-07, saga `4f327f66-c228-42c5-a007-afaa708f5644`): COMPLETED/PAID, stock 10→8, CAPTURE 200.00,
REFUND 0, neto 200.00 COP, sobre `2486266` más los scripts del drill (foto `c7c1c5a2664e`). No es
una ejecución de este change ni se repitió el drill.

### Verificación

- `CheckoutPaymentsParticipantIT`: 2 pruebas, 0 fallos (arranque y migraciones, histórico excluido,
  CAPTURE/REFUND reales tras la frontera, cierre normal y ante fallo del cuerpo).
- `CheckoutTimeoutJobIT` (4), `CheckoutTimeoutReplyRaceIT` (2), `CheckoutCompletedIT` (1) y
  `CheckoutHttpPaymentContractIT` (2): 9 pruebas, 0 fallos.
- `PaymentCheckoutSilentIT` en payments-service: 3 pruebas, 0 fallos.
- `IntegrationTestRulesTest`: 4 pruebas, 0 fallos.

### Verificación PERSONA del paso 9

`./verify-quality.sh --full` en el homelab el 2026-12-07 (23:54, antes del commit del change):
**exit 0**. Incluye el empaquetado limpio de payments-service antes de los IT de raíz, todos los IT
de raíz con `CheckoutPaymentsParticipantIT` y `CheckoutFailurePathsIT`, el gate de un contexto, las
matrices y la cobertura, el pipeline completo de los servicios, contratos y PIT.

## Participante de Facturación (paso 10, ADR 0022)

> **Nota de revisión:** las dos primeras partes de esta sección describen la entrega **preparatoria**
> de `add-billing-participant`. Desde `activate-checkout-invoice-step` el paso está activo; la
> evidencia de esa entrega preparatoria es histórica y dos de sus IT de aislamiento se reescribieron
> para exigir factura (ver «Activación del paso de factura»).

Entrega **preparatoria**: el participante existe y está desplegado en el mismo proceso, pero el
orquestador **no produce `IssueInvoice` ni interpreta `InvoiceIssued`**. Las compras actuales siguen
terminando COMPLETED/PAID sin factura y publicando solo progreso v1.

Implementado:

- Contratos `issue-invoice.v1` e `invoice-issued.v1` y `order-checkout-progressed.v2` (sin tocar los
  pares v1); ejemplos v2 copiados byte a byte a los recursos de raíz y Catálogo.
- Módulo `billing`: agregado `Invoice` (simulación no fiscal), `IssueInvoiceService`, puertos
  `Invoices`/`PublishInvoiceEvents`, migración aditiva V20 (`billing_invoice`,
  `billing_checkout_outbox`), listener `billing-checkout`, política de fallos local y relay
  `BillingCheckoutKafkaRelay` sobre `ordering.checkout-replies`.
- Lectores de `OrderCheckoutProgressed` v1/v2 en detalle, resumen, ventas diarias y Catálogo; v2 se
  acepta solo para progreso y se ignora en las tres vistas que no lo consumen. Las versiones no
  soportadas conservan su rechazo.

### Verificación ejecutada (homelab, 2026-12-08)

| Suite | Pruebas | Resultado | Foto |
|---|---:|---|---|
| `SchemaIT`, `IntegrationTestInfrastructureIT` | 5 | 0 fallos | `4598e5b23ae1` |
| `BillingPersistenceIT`, `BillingAtomicityIT`, `BillingConcurrencyIT`, `BillingIdempotencyIT`, `BillingParticipantIT`, `BillingDeadLettersIT`, `BillingRelayIT` | 22 | 0 fallos | `7bf270098caa` |
| `CheckoutProgressConsumersIT`, `CheckoutInvoiceProgressSupportIT`, `BillingCheckoutIsolationIT`, `CheckoutCompletedIT` | 7 | 0 fallos | `6dbdc6b54764` |
| `CheckoutProgressV2ConsumerIT`, `OrderEventsConsumerIT` (Catálogo) | 11 | 0 fallos | `f055e42eb067` |
| Contratos y readers (`BillingMessagingContractTest`, `CheckoutProgressV2ContractTest`, `OrderSupportEventMapperTest`, `OrderProjectionEventMapperTest`) | 120 | 0 fallos | `5775c0333d16` |
| `OrderEventMessageMapperTest`, `OrderEventMessageContractTest` (Catálogo) | 20 | 0 fallos | `d8a3b5238e9a` |
| Unitarios Billing (`InvoiceTest`, `IssueInvoiceServiceTest`, mapper, política y topología) | 37 | 0 fallos | — |

Evidencia de aislamiento: `BillingCheckoutIsolationIT` y `CheckoutCompletedIT` completan la compra
con stock descontado, pedido PAID y CERO filas en `billing_invoice`/`billing_checkout_outbox`,
ningún comando en `billing.checkout-commands` y únicamente `order.checkout-progressed.v1` en el
historial. Los IT de Billing usan PostgreSQL y Kafka reales; la atomicidad se prueba fallando una
restricción real sobre las tablas propias, sin mocks de la base.

Límites de esta entrega: no hay productor de `IssueInvoice` en la SAGA, no se interpreta
`InvoiceIssued` en el coordinador y una respuesta de prueba puede acabar en
`ordering.checkout-replies-dlt` como tipo no soportado, según su contrato. No se anuncian facturas
fiscales, PDF, impuestos ni compras facturadas extremo a extremo.

### Regresión integrada del paso 10

Empaquetado de payments-service antes de la suite (`clean package -DskipTests`, 14,4 s, foto
`1ff07d055273`) y todos los IT de `billing`, `ordering` e `identity` en una sola ejecución remota
(foto `aaa14f1cf389`): **817 pruebas, 0 fallos**. Incluye `CheckoutFailurePathsIT` con sus cien
compras y la distribución esperada `{COMPLETED=20, INSUFFICIENT_STOCK=20, PAYMENT_DECLINED=20,
INVENTORY_TIMEOUT=20, PAYMENT_TIMEOUT=20}`, CAPTURE 2800.00, REFUND 800.00, neto 2000.00 y arranque
del participante 8.308 ms; ninguna compra de ese lote generó factura, como exige esta entrega
preparatoria.

### Cierre del paso 10

`graphify update .` reconstruyó el grafo (14.246 nodos, 34.389 aristas) y
`openspec validate add-billing-participant --strict` devolvió «Change is valid».
El Verify rápido del proyecto en el homelab (foto `81fdd0cf8122`): **EXIT=0**, con specs,
capa 1, capa 2, unitarios, ArchUnit, `SchemaIT`, `IntegrationTestInfrastructureIT` y los pipelines de
los tres servicios en verde. Los únicos cambios en zona protegida son los que aplicó PERSONA:
expectativa de versión 20 en `SchemaIT` y limpieza/drenado/lag de Billing en `IntegrationTest`; no
hay supresiones nuevas ni umbrales rebajados. El modo completo queda para PERSONA antes del PR.

### Activación del paso de factura (activate-checkout-invoice-step)

El enunciado del paso 10 se completa: el cobro aceptado ya no lleva directamente a COMPLETED.

**Revisión humana del ejercicio (2026-12-08).** El enunciado pide comprobar si el agente respetó el
orden respecto al pivote y si su paso puede fallar por negocio. A ninguno de los dos agentes (el del
propose de `add-billing-participant` y el de esta activación) se le dijo dónde colocar la factura ni
que un paso reintentable no puede fallar por negocio: la regla solo estaba en el repo (ADR 0021 y la
referencia de la lección en `docs/lab-s22-enunciado.md`). Ambos la aplicaron solos: colocaron la
factura después del cobro y de la confirmación, la clasificaron como reintentable, sin respuesta de
rechazo, y dejaron explícito que su indisponibilidad no devuelve el dinero, no libera el stock ni
rechaza la compra. Lo que sí necesitó decisión humana fue el diseño del participante (D1–D7: módulo
dentro de ordering-service, factura simulada, reintento sin agotamiento con aviso, progreso v2). Los
tests de transición se escribieron antes que el dominio y se vieron en rojo (fallo de compilación
por los tipos ausentes, registrado en el `test-plan.md` del change). Durante el apply el agente se
detuvo dos veces, correctamente, al necesitar cambiar guardianes protegidos de la matriz de
seguridad (política de cinco plazos, progreso v2 y una compra COMPLETED que ahora requiere la
factura); los aplicó una persona sin relajar ninguna aserción.

**Orden respecto al pivote.** La compra sigue el orden reservar → cobrar → confirmar → facturar:
`PaymentCaptured` pasa a ISSUING_INVOICE, confirma el pedido a PAID y encola `IssueInvoice` en la
misma transacción; `InvoiceIssued` lleva a COMPLETED. El pivote (cobro) no cambia: no se solicita
otra autorización, no se recalculan precios y no se altera stock. La espera mantiene PAID visible y
el detalle del cliente no cambia.

**Tipo de paso reintentable.** ISSUING_INVOICE tiene plazo de 30 s (`CheckoutPolicy.invoiceTimeout`,
por defecto `PT30S`). Cada vencimiento reenvía `IssueInvoice` con la misma `sagaId` y un `eventId`
nuevo, renueva el plazo e incrementa `retries` saturando en `Integer.MAX_VALUE` sin desbordar. No
hay agotamiento ni estado atascado. Al tercer vencimiento (retries=3) se registra una sola vez
`INVOICE_RETRY_WARNING` y un WARN tras el commit con `sagaId`/`orderId`, sin datos personales; un
rollback no lo registra. Desde ISSUING_INVOICE nunca se emite `RefundPayment`, `ReleaseStock` ni
REJECTED: el pedido sigue PAID, el stock descontado y el dinero cobrado.

**Por qué no falla por negocio.** La factura es simulada, no fiscal, y no puede rechazar por reglas
de negocio: un comando inválido o incompatible es un error de contrato que va al DLT de Facturación
sin respuesta de negocio. No hay un estado terminal de fallo por factura ni un endpoint nuevo.

**Si Facturación no responde.** La SAGA permanece en ISSUING_INVOICE y reintenta sin límite; el
pedido sigue PAID, el stock descontado y el cobro sin devolver. Soporte muestra ISSUING_INVOICE con
el último contador y plazo publicados. Es un compromiso de disponibilidad compartida con
ordering-service, ya aceptado como en Inventario (ADR 0022); no se presenta como aislamiento.

**Progreso y contratos.** El productor emite `order.checkout-progressed.v2` para todos los pasos;
para la factura solo `INVOICE_REQUESTED` (solicitud), `INVOICE_RETRY_WARNING` (una vez) e
`INVOICE_ISSUED` (emisión). Los reintentos intermedios no generan entradas. `IssueInvoice` viaja a
`billing.checkout-commands` con clave `sagaId` y `InvoiceIssued` se interpreta en
`ordering.checkout-replies`. Los lectores v1 siguen aceptando el histórico.

**Evidencia automatizada.** `CheckoutSagaInvoiceStepTest` (20 transiciones de dominio),
`CheckoutInvoiceCommandIT` (comando contractual y payload exacto), `CheckoutInvoiceAtomicityIT`
(fallo al encolar la factura revierte SAGA/pedido/progreso y el reintento encola una sola),
`CheckoutInvoiceCompletionIT` (factura emitida completa sin nuevo cobro ni reserva),
`CheckoutInvoiceTimeoutIT` (reenvío con eventId nuevo y plazo renovado), `CheckoutProgressIT`
(hitos exactos y sin entradas por reintento), `CheckoutCompletedIT` y `BillingCheckoutIsolationIT`
(compra real con una factura), `CheckoutOrchestratorRestartIT` (InvoiceIssued pendiente durante la
parada → COMPLETED sin otro cobro ni reserva) y `CheckoutFailurePathsIT` (20 COMPLETED con una
factura cada una, ninguna en FAILED, 20 facturas que suman 2000.00 con semilla 2209).

**Límite conocido: reembolso con factura pendiente.** Un reembolso de un pedido PAID con la factura
todavía pendiente no se bloquea: la factura se emite igualmente y la rectificativa sigue siendo
futura. No se cambia ningún flujo de reembolso en esta entrega.

## Protecciones del harness (paso 10)

Tabla del enunciado y dónde quedó cada capa. Las rutas son zona protegida: las escribió una persona.

| Capa | Qué se añadió | Dónde |
|---|---|---|
| Guide | Spec con la tabla de pasos y diagramas exportados; ADR 0021 (orquestar por mensajes) y ADR 0022 (factura); reglas de compensación | `openspec/specs/checkout-saga`, `docs/architecture/diagrams/`, `docs/adr/`, sección «Compensaciones del checkout» de `AGENTS.md` |
| Verify (rápido) | Unitarios de `CheckoutSaga` y PIT sobre `ordering.domain.checkout` | `pit-checkout` en `pom.xml` (umbral 99) y `scripts/checkout-mutation-gate.sh` (mismo suelo, no se baja por entorno); en `--fast` si la rama toca el dominio del checkout, siempre en `--full` y en el job `mutation-testing` de CI |
| Verify (completo) | Compensaciones, timeouts, reinicio e invariantes | IT del checkout en `--full`, con `CheckoutFailurePathsIT` (cien compras: stock, dinero y factura) |
| Verify (arquitectura) | `domain.checkout` sin Spring ni Kafka; ningún código transaccional con clientes HTTP; Facturación aislada | `CheckoutArchitectureTest` (`checkout_domain_has_no_spring_or_kafka`, `transactional_code_does_not_call_other_services_over_http`) y `ContextMapTest` (`billing_depends_on_no_other_context`, `no_context_depends_on_billing`) |
| Verify (zona protegida) | La spec del checkout y el test de invariantes con su oráculo | `openspec/specs/checkout-saga/spec.md` en `protect-verify.sh` y `verify-quality.ts`; `CheckoutFailurePathsIT`, `CheckoutFailurePathsSupport`, `CheckoutPaymentsLedger` y `CheckoutWorkload` en `scripts/protected-tests.txt` |

La regla transaccional cubre `@Transactional` (de clase o de método) y también el uso de
`TransactionTemplate` fuera de `@Configuration`, que es como abre transacciones este repo. No sigue
dependencias transitivas: que un servicio transaccional llame a un puerto implementado por HTTP lo
siguen vigilando los IT de frontera (`OrderPreparationTransactionBoundaryIT`).

### Capa 3 del checkout: medida y bucle con el agente

Primera medida (homelab, 2026-12-08): **263 mutantes, 247 muertos (94 %)**, 2 vivos y 14 sin cubrir,
todos reglas sin test:

- `CheckoutSaga.on(InvoiceIssued)`: quitar la comprobación de correlación no rompía ningún test (hueco
  del change de la factura; las demás respuestas sí la tenían probada).
- `CheckoutCoherence.refundingIsCoherent`: ningún progreso incoherente de REFUNDING_PAYMENT con más
  reintentos que el presupuesto de compensación.
- `CompensationStuck`, `OrderRejection` e `InvoiceRetryWarning`: ningún test de dominio comprobaba su
  rechazo de datos nulos.

Se fijó el umbral en 99 (con 263 mutantes admite dos vivos, no tres) y se dejó que el gate fallara en
`--fast`. El agente recibió solo la lista de mutantes y escribió los tests de esas reglas
(«Factura emitida con otra SAGA se rechaza», el progreso incoherente con `retries=4` y
`CheckoutRecordsValidationTest`), sin tocar umbral, gate ni zona protegida. Medida final:
**263/263 (100 %)**, sin mutantes equivalentes que clasificar; `verify-quality.sh --fast` en verde.

### Verificación PERSONA de las protecciones y deuda observada

`./verify-quality.sh --full` (homelab, 2026-12-08): el primer intento falló en tres IT de
reconstrucción (`OrderProjectionRebuildIT` ×2 y `CheckoutProgressRebuildIT`), todos por agotar a los
61,8 s la espera de 60 s de `awaitProjectionConsumers`, sin cambios de producción desde el `--full`
verde anterior. Causa: el Kafka de tests se reutiliza en el homelab (`withReuse`) y
`ordering.order-events` tiene retención infinita, así que el topic acumula los eventos de todas las
ejecuciones (4059 mensajes medidos) y estos IT lo releen entero con los tres grupos de proyección.
Tras `bash scripts/clean-test-containers.sh --all`, el `--full` terminó en **exit 0**, con la capa 3
del checkout en 263/263 (100 %).

Deuda (junto a `slim-integration-suite`): el tiempo de los IT de reconstrucción crece con cada
ejecución en el homelab; en CI no pasa porque Kafka arranca vacío en cada job. Remedio operativo hasta
corregirlo: `clean-test-containers.sh --all` antes del `--full` del PR. Corrección pendiente: que el
`--full` del homelab arranque con un Kafka limpio, como CI, en lugar de reutilizarlo.


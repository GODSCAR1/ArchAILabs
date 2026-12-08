# Mapa de contextos

Sale del Event Storming del lab S19 (`docs/domain/event-storming.md`, paso 6). Lo fija el ADR
`docs/adr/0013-limites-de-los-bounded-contexts.md`, y la forma de integrarse está en
`docs/adr/0014-integracion-entre-contextos.md`. Lo vigila `ModuleBoundariesTest`: una dependencia entre
módulos que no esté en la tabla de relaciones rompe el build. Para añadirla hay dos caminos. Si es
legítima, primero se cambia este mapa (decisión humana, con ADR). Si no lo es, se corrige el código.

**Servicios (lab S23, ADR 0017):** Catálogo vive en `catalog-service/`; Pedidos, Precios, Inventario,
Identidad y `exports` siguen en la raíz (`ordering-service`); `payments-service/` simula la pasarela de
pagos. Entre servicios, las consultas van por HTTP y los efectos por eventos en Kafka (lab S24, `docs/events.md`);
las relaciones de dentro de la raíz siguen en proceso.

**Datos de payments-service (lab S23, ADR 0017 §2):** es dueño de la tabla de autorizaciones de su
esquema `payments` (usuario propio de PostgreSQL); la clave de idempotencia es única por sujeto del JWT.
Ningún otro servicio ni módulo accede a esa tabla. `OrderPayments`/`PaymentGateway` retirados de ordering;
columnas históricas conservadas; autorización HTTP propia de payments-service no cambia.

**Participante de Pagos del checkout (lab S22, ADR 0021):** payments-service es dueño de
`payments.checkout_payment`, `payments.fake_gateway_operation` y `payments.checkout_reply_outbox`. El pago
tiene id igual a `sagaId` y conserva su marca de anulación; los movimientos simulados y las respuestas se
guardan en su esquema `payments`. Ningún otro servicio accede a estas tablas. Las autorizaciones HTTP de
`payments.authorizations` no cambian; `OrderPayments`/`PaymentGateway` se retiran de ordering.

**Datos de ordering para CQRS (lab S21, ADR 0018):** `ordering` es dueño de `outbox_event` (todos los eventos
del pedido, con su versión; no se borran filas) y de las
colecciones de MongoDB de sus read models (`order_summaries`, `order_details`, `daily_sales_contributions`,
`daily_sales` y sus versiones `_v2`). Ningún otro módulo ni servicio las lee ni las escribe: quien necesite
estos datos reacciona a los eventos.

**Datos de inventory para publicar el stock (lab S24, ADR 0020):** `inventory` es dueño de `stock` (con su
`stock_version`) y de `inventory_stock_outbox`. Nadie más las lee ni las escribe: Catálogo recibe el saldo por el topic
`inventory.stock-levels`. `order_confirmation_outbox` (de `ordering`) ya no se usa y se borra en la V17 junto con `projection_checkpoint` y `projection_failure`.

**Participante de Inventario del checkout (lab S22, ADR 0021):** `inventory` es dueño de `stock_reservation`
(id igual a `sagaId`, con su marca de liberación anticipada) y de `inventory_checkout_outbox` (respuestas al
orquestador). Nadie más las lee ni las escribe. Inventario sigue en el proceso de ordering-service, pero en la
SAGA participa como si fuera remoto: recibe comandos y responde por Kafka. La creación HTTP inicia la SAGA;
la única integración síncrona de stock restante es release para cancelación legada.

**Orquestador de checkout (lab S22, ADR 0021):** `ordering` es dueño de `checkout_saga` (snapshot completo,
plazo y versión optimista, una SAGA por pedido) y de `checkout_command_outbox` (comandos remotos con clave
`sagaId`, separado de `outbox_event`). Ningún otro contexto accede a estas tablas. Ordering consume
`ordering.checkout-replies` con `checkout-orchestrator`; confirma y rechaza localmente en la misma transacción
que guarda la SAGA y sus comandos. La creación HTTP inicia la SAGA; la única integración síncrona de stock
restante es release para cancelación legada.

**Participante de Facturación del checkout (lab S22, ADR 0022):** `billing` vive dentro de
ordering-service y es dueño exclusivo de `billing_invoice` y `billing_checkout_outbox`. Guarda
facturas simuladas, no fiscales (invoiceId, orderId, sagaId, total, currency, issuedAt) y sus
respuestas durables. La emisión es idempotente por sagaId; factura y respuesta comparten la
transacción de Billing. Ningún otro contexto lee ni escribe sus tablas, y Billing no consulta la
persistencia de Pedidos, Inventario, Pagos ni Identidad: no hay FK a pedidos ni llamadas en memoria
al coordinador. Desde `activate-checkout-invoice-step`, el checkout produce `IssueInvoice` después de
confirmar el cobro, interpreta `InvoiceIssued` y publica el progreso en v2; los lectores aceptan v1 y v2.

## Contextos

| Contexto | Módulo | Responsabilidad | Agregados | Subdominio |
|---|---|---|---|---|
| Pedidos | `ordering` | Ciclo del pedido: creación, pago, confirmación y cancelación | `Order` | **core** |
| Precios y promociones | `pricing` | Importe del pedido, cupones y descuentos por volumen | `Coupon`; `OrderPricing` como servicio de dominio | **core** |
| Catálogo | `catalog` | Alta, publicación y retirada de productos, búsqueda, ficha y disponibilidad visible | `Product` | supporting |
| Inventario | `inventory` | Saldo de stock, reservas y liberaciones | `StockBalance` | supporting |
| Identidad y acceso | `identity` | Registro, login, tokens y roles | `UserAccount`, `RefreshToken`, `PasswordResetToken` | generic |
| Pagos y riesgo | dentro de `ordering` (`PaymentGateway`, `OrderPayments`) | Intento de pago, cobro, anulación, reembolso, contracargos y retención por fraude | Intento de pago | generic (pasarela) + supporting (riesgo) |
| Envíos | sin módulo | Preparación, apartado físico, expedición, seguimiento y entrega fallida | Envío | supporting |
| Devoluciones | sin módulo | Solicitud, recepción, revisión y resultado | Devolución | supporting |
| Facturación | `billing`, en ordering-service | Emisión simulada y durable de la factura de una compra; la factura rectificativa sigue siendo futura | `Invoice` (simulada, no fiscal) | generic |
| Atención al cliente | sin módulo | Incidencias y avisos al cliente | Incidencia | supporting |

**No son contextos:** `exports` no tiene eventos en el tablero (es un detalle técnico de descarga de
ficheros). Notificaciones es un adaptador del proveedor de correo dentro del contexto que avisa.

**Shared kernel:** `pricing.domain.model` (`Money`, `OrderPricing`, `PricingOrder`, `PricingLine`),
compartido por Precios y Pedidos. Ver el ADR 0013.

## Mapa

```mermaid
flowchart LR
  CAT[Catálogo<br/>catalog · supporting]
  PRE[Precios y promociones<br/>pricing · core]
  PED[Pedidos<br/>ordering · core]
  INV[Inventario<br/>inventory · supporting]
  IDE[Identidad y acceso<br/>identity · generic]
  PAG[Pagos y riesgo<br/>en ordering]
  ENV[Envíos<br/>futuro]
  DEV[Devoluciones<br/>futuro]
  FAC[Facturación<br/>billing · generic]
  ATE[Atención al cliente<br/>futuro]
  PSP{{Pasarela de pagos}}
  TRA{{Transportista}}

  CAT -- "1 · C/P + ACL: precios" --> PED
  INV -- "2 · C/P + ACL: reservar/liberar" --> PED
  PRE <-. "3 · shared kernel" .-> PED
  PED -- "4 · OHS: ordering.api" --> IDE
  PSP -- "5 · ACL" --> PAG
  PED -. "6 · eventos de pedidos (Kafka)" .-> CAT
  INV -. "6b · evento StockLevelChanged (Kafka)" .-> CAT
  INV -- "6c · OHS: inventory.api" --> IDE
  PED -. "7 · evento Pedido confirmado" .-> ENV
  TRA -. "8 · ACL" .-> ENV
  ENV -. "9 · evento Envío entregado" .-> DEV
  DEV -. "10 · evento Devolución aprobada" .-> PAG
  DEV -. "11 · evento Producto reincorporado" .-> INV
  PAG -. "12 · conformista" .-> FAC
  PED <-. "5c · comandos/respuestas Kafka" .-> FAC
  PED -. "13 · conformista (read models)" .-> ATE
```

La flecha va de upstream a downstream: el downstream depende del upstream. Las líneas continuas existen
en el código. Las discontinuas son eventos de dominio (la fila 6 existe, pero al revés: ver abajo) o
contextos futuros.

## Relaciones (aguas arriba → aguas abajo)

| # | Upstream → Downstream | Patrón | Se integra por | Desde (código) | Estado |
|---|---|---|---|---|---|
| 1 | Catálogo → Pedidos | Cliente-proveedor, Pedidos con ACL | HTTP a catalog-service: precios fijados al crear antes de transacción (`/internal/catalog/prices`, JWT del usuario) y nombres capturados al crear (`/internal/catalog/products`); los GET usan snapshots, no consultan Catálogo (ADR 0018) | `ordering.infrastructure.adapters.out.catalog`, `config` | ✅ (ADR 0017, 0018) |
| 2 | Inventario → Pedidos | Cliente-proveedor, Pedidos con ACL | `inventory.api.InventoryFacade.release` desde `OrderCancelledListener`, solo PENDING legado sin SAGA (ADR 0016); reserva nueva por mensajes (ADR 0021). | `ordering.infrastructure.adapters.out.inventory`, `config` | ✅ con deuda (abajo) |
| 2b | Pedidos ⇄ participante de Inventario | Comandos y respuestas con lenguaje publicado, SAGA orquestada | `inventory.checkout-commands` / `ordering.checkout-replies`, clave `sagaId`; comandos por `checkout_command_outbox`; ordering declara respuestas y DLT; respuestas por `inventory_checkout_outbox` | `ordering.infrastructure.adapters.out.messaging` → `inventory.infrastructure.adapters.in.messaging`; `inventory.infrastructure.adapters.out.messaging` → `ordering.infrastructure.adapters.in.messaging` | ✅ participantes y orquestador conectados a POST /api/orders 202 (ADR 0021, change 4b) |
| 3 | Precios ⇄ Pedidos | Shared kernel | `pricing.domain.model` | `ordering.infrastructure.adapters.out.catalog`, `config` | ✅ |
| 4 | Pedidos → Identidad | Open host service (Pedidos publica `ordering.api` e Identidad lo implementa) | `CurrentOrderActor`, `CustomerRegistrationFacade` (`register` es un efecto síncrono, ADR 0016) | `identity.infrastructure.adapters.out.ordering`, `config` | ✅ |
| 5 | Pasarela de pagos → Pagos | ACL | API de autorización propia de payments-service (JWT del usuario) | — | retirada de ordering en 4b; API de autorización propia de payments-service conservada |
| 5b | Pedidos ⇄ participante de Pagos | Comandos y respuestas con lenguaje publicado, SAGA orquestada | `payments.checkout-commands` / `ordering.checkout-replies`, clave `sagaId`; comandos por `checkout_command_outbox`; ordering declara respuestas y DLT; respuestas por `payments.checkout_reply_outbox` | `ordering.infrastructure.adapters.out.messaging` → `payments.infrastructure.adapters.in.messaging`; `payments.infrastructure.adapters.out.messaging` → `ordering.infrastructure.adapters.in.messaging` | ✅ participantes y orquestador conectados a POST /api/orders 202 (ADR 0021, change 4b) |
| 5c | Pedidos ⇄ participante de Facturación | Comandos y respuestas con lenguaje publicado, SAGA orquestada | `billing.checkout-commands` / `ordering.checkout-replies`, clave `sagaId`; respuestas por `billing_checkout_outbox` | `ordering.infrastructure.adapters.out.messaging` → `billing.infrastructure.adapters.in.messaging`; `billing.infrastructure.adapters.out.messaging` → `ordering.infrastructure.adapters.in.messaging` | ✅ activo: el orquestador envía `IssueInvoice` tras confirmar el cobro y completa la compra con `InvoiceIssued` (`activate-checkout-invoice-step`, ADR 0022) |
| 6 | Pedidos → Catálogo | Lenguaje publicado (evento) | `ordering.order-events` (`OrderPlaced`, `OrderConfirmed`, `OrderCancelled`) → `product_sales_view`; Catálogo ignora los datos personales (ADR 0019) | `ordering.infrastructure.adapters.out.messaging` → `catalog.infrastructure.adapters.in.messaging` | ✅ (lab S24) |
| 6b | Inventario → Catálogo | Lenguaje publicado (evento) | `inventory.stock-levels` (`StockLevelChanged`, saldo absoluto versionado, topic compactado) → disponibilidad visible | `inventory.infrastructure.adapters.out.messaging` → `catalog.infrastructure.adapters.in.messaging` | ✅ (ADR 0020) |
| 6c | Inventario → Identidad | Open host service (Inventario publica el puerto e Identidad lo implementa) | `inventory.api.ServiceTokens` (token de servicio para las llamadas sin usuario) | `identity.infrastructure.adapters.out.inventory`, `config` | ✅ (ADR 0017) |
| 7 | Pedidos → Envíos | Cliente-proveedor por evento | `Pedido confirmado` | — | futuro |
| 8 | Transportista → Envíos | ACL | Estados del envío | — | futuro |
| 9 | Envíos → Devoluciones | Cliente-proveedor por evento | `Envío entregado` | — | futuro |
| 10 | Devoluciones → Pagos | Cliente-proveedor por evento | `Devolución aprobada en la revisión` → reembolso | — | futuro |
| 11 | Devoluciones → Inventario | Cliente-proveedor por evento | `Producto reincorporado al stock` | — | futuro |
| 12 | Pedidos, Pagos → Facturación | Conformista | `Pedido confirmado`, `Cobro anulado`, `Reembolso emitido` | — | futuro (la emisión del checkout va por 5c; las rectificativas por anulación o reembolso siguen pendientes) |
| 13 | Pedidos, Envíos, Devoluciones → Atención | Conformista (read models) | Estado del pedido y del envío | — | futuro |

## Dependencias prohibidas (las vigila ArchUnit)

| Regla | Test | Por qué |
|---|---|---|
| Sin ciclos entre módulos | `ModuleBoundariesTest.modules_are_free_of_cycles` | ADR 0012, 0013 |
| Un módulo solo usa el paquete publicado de otro, y solo desde `infrastructure` | `ModuleBoundariesTest.modules_only_use_the_published_api_of_other_modules` | ADR 0012, 0014 |
| Catálogo no depende de Pedidos, Inventario, Precios ni Identidad (es upstream de todos) | `ContextMapTest.catalog_depends_on_no_other_context` | ADR 0013 |
| Inventario no depende de ningún otro contexto | `ContextMapTest.inventory_depends_on_no_other_context` | ADR 0013 |
| Precios no depende de ningún otro contexto (es el dueño del shared kernel) | `ContextMapTest.pricing_depends_on_no_other_context` | ADR 0013 |
| Identidad solo depende de `ordering.api` y de `inventory.api` (implementa sus open host services) | `ContextMapTest.identity_only_depends_on_the_ordering_open_host` | ADR 0013, 0017 |
| `exports` no depende de ningún contexto ni nadie depende de él | `ContextMapTest.exports_is_isolated` | ADR 0013 |
| Ningún módulo accede a entidades JPA, repositorios ni documentos Mongo de otro | `ContextMapTest.no_module_touches_another_modules_persistence` | ADR 0014 §3 |
| Ningún módulo nombra en SQL una tabla de otro (sin excepciones desde el lab S23) | `TableOwnershipTest` (lee el código fuente: ArchUnit no ve strings SQL) | ADR 0014 §3, 0017 |

## Paquete publicado de cada módulo

| Módulo | Publica | Qué es |
|---|---|---|
| `catalog` | API HTTP de catalog-service | `/internal/catalog/prices` (precios para un pedido) y `/internal/catalog/products` (identificador, SKU y nombre actual de unos productos; lab S23 paso 8). `/internal/catalog/stock` se retiró en el lab S24 (ADR 0020) |
| `inventory` | `inventory.api` | `InventoryFacade` (solo liberar stock legado), `StockProjection` (desde el lab S24 no llama a Catálogo: el stock sale por eventos, ADR 0020) y `ServiceTokens` (lo implementa identity) |
| `ordering` | `ordering.api` | `CustomerRegistrationFacade` (alta del cliente) y `CurrentOrderActor` (lo implementa identity) |
| `pricing` | `pricing.domain.model` | Shared kernel sin fachada: `OrderPricing`, `PricingOrder`, `PricingLine`, `Money` |
| `identity` | nada | Nadie depende de identity: implementa los puertos de `ordering.api` e `inventory.api` |
| `exports` | nada | Módulo aislado |
| `billing` | nada | Solo contratos Kafka (`IssueInvoice`/`InvoiceIssued`, ADR 0022); sin fachada Java |

## Deuda conocida

- **`inventory.api` publica tipos de su dominio** (lab S12, congelada en `src/test/resources/archunit_store/`).
  `InventoryFacade` ya no publica `ReservationResult`, pero sigue recibiendo `StockLine` de
  `inventory.domain.model` para release, así que los adaptadores de ordering dependen del dominio de inventory. Corrección: tipos propios en
  `inventory.api` y traducción dentro de inventory.
- **Filas 6 y 6b resueltas en el lab S24** (ADR 0019 y 0020): Catálogo se suscribe a los eventos de pedidos y a
  los cambios de stock; ya no hay llamadas HTTP provisionales de stock ni ruta interna de escritura en catalog-service.
- **`Order.refund` mezcla *Cobro anulado* y *Reembolso*** (prueba del cambio del lab S19).
  `OrderPayments`/`PaymentGateway` retirados de ordering; columnas históricas conservadas;
  autorización HTTP propia de payments-service no cambia.
- **Liberación de stock y alta de cliente síncronas** (lab S20, ADR 0016). `ordering` llama a
  `InventoryFacade.release` e `identity` a `CustomerRegistrationFacade.register`: son órdenes a otro
  contexto, no reacciones a un evento. Pasan a evento en la Sección 39.

## Prueba del cambio (lab S19)

| Funcionalidad | Contextos que tocó | Lectura |
|---|---|---|
| Buscador (S09) | 1: Catálogo | Frontera bien puesta |
| Caché del catálogo (S11) | 1: Catálogo | La invalidación (`ProductChanged`) es interna |
| Refresh tokens (S12) | 1: Identidad | Frontera bien puesta |
| Cupones | 1: Precios | Cuadra, pero el cupón no llega al checkout. Al conectarlo tocará Precios y Pedidos (shared kernel) |
| Reembolso (S12) | 2: Pedidos + Identidad (rol) | Para negocio toca Devoluciones, Pagos y Facturación. Pedidos absorbió conceptos ajenos |

## Comprobación contra el código (lab S18, paso 5)

Las dependencias reales entre módulos (imports de `src/main`) coinciden con la tabla: identity →
ordering.api (5 imports), ordering → catalog.api (5), ordering → inventory.api (3), ordering →
pricing.domain.model (4) y ordering → inventory.domain.model (2: la deuda de arriba).

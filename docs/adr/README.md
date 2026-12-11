# Architecture Decision Records

Una decisión por fichero, numerada y sin reescribir. Para cambiar una decisión aceptada se crea un ADR nuevo
que la sustituye, y en el antiguo solo se cambia el estado a `sustituido por NNNN`. Formato: estado,
contexto con evidencias, decisión verificable (cómo se comprueba), consecuencias (al menos dos negativas) y
alternativas en una línea. Si un ADR ocupa más de una pantalla, la discusión va a un RFC y aquí queda la
decisión.

| ADR | Decisión | Estado | Verificación |
|---|---|---|---|
| [0007](0007-buscador-y-concurrencia-del-catalogo.md) | Buscador y concurrencia del catálogo | aceptado | tests del buscador (lab S09) |
| 0008 | — (número sin usar) | — | — |
| [0009](0009-catalogo-en-mongodb.md) | Catálogo en MongoDB | propuesto | — |
| [0010](0010-cache-multinivel.md) | Caché multinivel (Caffeine + Redis) para la ficha de producto | aceptado | tests de caché (lab S11) |
| [0011](0011-autenticacion-refresh-y-version-de-sesion.md) | Autenticación stateless, refresh tokens rotatorios y versión de sesión | aceptado | tests de seguridad (lab S12) |
| [0012](0012-arquitectura-hexagonal.md) | Arquitectura hexagonal estricta (ordering como referencia) | aceptado | `HexagonalArchitectureTest`, `ModuleBoundariesTest`, `ConventionsTest` |
| [0013](0013-limites-de-los-bounded-contexts.md) | Límites de los bounded contexts, subdominios y shared kernel | aceptado | `ContextMapTest` |
| [0014](0014-integracion-entre-contextos.md) | Consultas por puertos publicados, efectos por eventos, sin tablas ajenas | aceptado | `ContextMapTest`, `TableOwnershipTest`, `ModuleBoundariesTest` |
| [0015](0015-stock-insuficiente-tras-el-cobro.md) | Stock insuficiente tras el cobro: el cliente elige en 48 h y las roturas parciales se anulan por línea | aceptado (negocio: Oscar Torrens) | escenarios del change `handle-stock-shortage-after-payment` |
| [0016](0016-efectos-sincronos-de-liberacion-y-alta-de-cliente.md) | Liberación de stock y alta de cliente como efectos síncronos catalogados (amplía el 0014) | aceptado | `ContextMapTest`, `validate` de Structurizr |
| [0017](0017-separacion-en-servicios-y-llamadas-sincronas.md) | Separación en catalog-service, payments-service, gateway y raíz como ordering-service; interacciones síncronas con timeout y estrategia de fallo; el stock lo empuja Inventario | aceptado | tests de WireMock y del gateway, Spectral y oasdiff |
| [0018](0018-cqrs-en-ordering.md) | CQRS en Pedidos: comandos en PostgreSQL, consultas desde vistas MongoDB proyectadas desde el outbox (desde el lab S24, por `ordering.order-events`) | aceptado, enmendado | proyectores, runners y reconstrucción (lab S21), `OrderingReadModelArchitectureTest` |
| [0019](0019-datos-personales-en-eventos-de-pedidos.md) | `OrderPlaced` lleva `customerId` y `customerName` en `ordering.order-events` con `retention.ms=-1`; solo los usan las proyecciones internas de ordering | aceptado | `OrderEventsContractDocumentationTest` |
| [0020](0020-publicacion-de-stock-por-eventos.md) | Inventario publica el saldo absoluto y versionado en `inventory.stock-levels` (compactado) desde su propio outbox; se retiran el PUT de stock y el outbox de confirmación (sustituye las filas de stock del 0017) | aceptado | escenarios de `publish-stock-levels-to-kafka`, `TableOwnershipTest`, `CatalogSecurityMatrixIT` |
| [0021](0021-checkout-como-saga-orquestada.md) | El checkout es una SAGA orquestada (`CheckoutSaga`) con comandos y respuestas por Kafka vía outbox; Inventario participa como remoto; 202 y retirada de `/confirmation`; `REJECTED` (modifica 0014 y 0015) | aceptado | escenarios de `checkout-saga`, PIT de `ordering.domain.checkout` |
| [0022](0022-facturacion-como-participante-de-la-saga.md) | Facturación es el módulo `billing` de ordering-service y participa en la SAGA por Kafka (`IssueInvoice`/`InvoiceIssued`, outbox propio); factura simulada no fiscal, idempotente por sagaId; paso reintentable después de confirmar; `OrderCheckoutProgressed` v2 (amplía 0021) | aceptado | escenarios de `billing-checkout`, `TableOwnershipTest` |
| [0023](0023-politica-de-resiliencia.md) | Política de resiliencia: solo reintenta el adaptador de la pasarela (retry + circuit breaker + bulkhead, fallback en la capa exterior); circuito por servicio en el gateway sin reintento; último precio conocido 15 min; bulkhead del checkout; llamada a la pasarela fuera de la transacción; `PaymentUnavailable`; valores derivados de las medidas del lab S25 (amplía 0017 y 0021) | aceptado | `PaymentGatewayResilienceIT`, `CatalogPricesFallbackIT`, `GatewayCircuitBreakerIT`, E2E con Toxiproxy, ArchUnit de anotaciones de resiliencia |

Mapa de contextos y glosario: `docs/domain/`.

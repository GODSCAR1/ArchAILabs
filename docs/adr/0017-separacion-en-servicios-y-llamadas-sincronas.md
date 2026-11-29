# ADR 0017 — Separación en servicios y llamadas síncronas entre ellos

- Estado: aceptado (lab S23, 2026-11-28)
- Evidencias: `docs/lab-s23.md`, `docs/lab-s20.md` (dependencias reales entre módulos), `docs/architecture/workspace.dsl`
- Relacionados: ADR 0013 (contextos), ADR 0014 (integración entre contextos), ADR 0016 (efectos síncronos), ADR 0011 (JWT)

## Contexto

- El enunciado del lab parte de tres módulos (catalog, ordering, payments). El repo tiene seis
  (catalog, ordering, inventory, pricing, identity, exports) y ningún módulo payments: Pedidos
  autoriza el cobro con `RestPaymentGateway` contra una pasarela externa (`shop.payments.base-url`).
- Todo el pipeline (`verify-quality.sh`, hooks, OpenSpec, ArchUnit, zona protegida) apunta a la raíz.
- `CatalogStockProjectionJob` lee la tabla `stock` de Inventario con SQL (excepción del ADR 0014):
  separado Catálogo, esa lectura es imposible.
- `OrderConfirmationRelay` llama a `CatalogStockProjection.synchronize` dentro de la transacción que
  bloquea la fila del outbox (`for update skip locked`).
- El relay y el job de proyección son procesos programados: no tienen JWT de usuario que reenviar.

## Decisión

1. **Servicios.**
   - `catalog-service/` (nuevo): módulo `catalog` completo, con MongoDB y Redis propios.
   - Raíz = `ordering-service`: `ordering`, `inventory`, `pricing`, `identity` y `exports` siguen en la
     misma aplicación. Las llamadas entre ellos (ADR 0016) siguen en proceso: no son interacciones
     entre servicios.
   - `payments-service/` (nuevo): simula la pasarela. `POST /api/payments/authorizations` con
     `Idempotency-Key`; guarda cada autorización en su esquema `payments` de PostgreSQL, con usuario
     propio, y aprueba o rechaza con una regla simple de importe.
   - `gateway/` (nuevo): única puerta de entrada; no tiene dominio.
2. **Datos.** Ningún servicio lee tablas o colecciones de otro. `ordering-service` mantiene su esquema
   actual; `payments-service` tiene su esquema y su usuario. Nada de módulo `common` con DTOs de negocio.
3. **Interacciones entre servicios.** Criterio: ¿necesita la respuesta para continuar?

| Interacción | ¿Necesita la respuesta para continuar? | Tipo | Si el otro servicio no responde |
|---|---|---|---|
| ordering-service pide precios a catalog-service al confirmar un pedido (primer intento, sin importe fijado) | Sí | Síncrona, `@HttpExchange` | 503 con `Retry-After` y ProblemDetail de pedidos; el intento de cobro no se inicia y el pedido sigue `PENDING` |
| ordering-service pide precios: un producto no existe (404) | Sí | Síncrona, `@HttpExchange` | Sin cambio: 422 `payment-price-unavailable` |
| ordering-service autoriza el cobro en payments-service | Sí | Síncrona, OpenFeign y luego `@HttpExchange` | Sin cambio: timeout → 504 `payment-timeout`, caída → 502 `payment-unavailable`; el intento se abandona, el pedido vuelve a `PENDING` y se puede reintentar |
| payments-service rechaza el cobro (402 o 409) | Sí | Síncrona | Sin cambio: 402 `payment-declined`; se conserva el importe |
| Inventario publica el stock de los productos de un pedido confirmado (el relay del outbox llama a `inventory.api.StockProjection`, que envía el stock a catalog-service) | No | Evento (Sección 39). Provisional: llamada HTTP de ordering-service a catalog-service con token de servicio | La fila del outbox queda pendiente y el relay la reintenta en la siguiente pasada |
| Inventario publica periódicamente el stock de todos los productos (el job sale de Catálogo y pasa a Inventario) | No | Evento (Sección 39). Provisional: llamada HTTP con token de servicio | La proyección de Catálogo conserva el último valor hasta la siguiente pasada |
| catalog-service, payments-service y gateway obtienen la clave pública del JWKS de ordering-service (Identidad) | Sí, al validar el primer token | Síncrona y cacheada | Con la clave en caché siguen validando; sin ella, 401 |
| Ficha de producto: resumen de reseñas | No | Lectura con fallback (lección 3) | La ficha se devuelve sin resumen |

4. **Ninguna llamada HTTP dentro de una transacción de base de datos.** El relay deja de llamar con la
   fila bloqueada: lee la fila pendiente, llama fuera de la transacción y marca `processed_at` con
   `where processed_at is null`. `synchronize` es idempotente (recalcula desde el stock actual), así
   que procesar dos veces el mismo evento no cambia el resultado.
5. **Tiempos.** Cada cliente tiene connect y read timeout propios. Catálogo: respuesta en menos de 2,5 s
   aunque catalog-service tarde 3 s. Pagos: se mantiene `shop.payments.timeout` (PT2S).
6. **Stock: lo empuja su dueño.** Inventario envía `{productId, available}` a un endpoint interno de
   catalog-service (`/internal/**`, que el gateway no enruta). El relay deja de usar
   `catalog.api.CatalogStockProjection` y usa un puerto publicado nuevo, `inventory.api.StockProjection`
   (cambio de frontera aprobado aquí: se actualizan `docs/domain/context-map.md` y la lista de
   `ContextMapTest` en el paso 2). catalog-service no hace llamadas salientes.
7. **Llamadas sin usuario.** ordering-service firma un token de servicio con la clave de Identidad
   (mismo emisor, sujeto `ordering-service`, rol `SERVICE`, vida corta) y una audiencia propia,
   `catalog-service`, distinta de la de los usuarios (`shop.jwt.audience`). Así ningún servicio lo acepta
   como token de usuario: la raíz lo rechaza con 401 sin conocer el rol. En catalog-service,
   `PUT /internal/catalog/stock` solo acepta esa audiencia con rol `SERVICE`; `GET /internal/catalog/prices`
   acepta el JWT del usuario reenviado (punto 8), como el resto de rutas autenticadas.
   Inventario lo pide a un puerto que publica él mismo, `inventory.api.ServiceTokens`, y lo implementa
   Identidad (open host service, como `ordering.api.CurrentOrderActor`). Si Inventario dependiera de
   `identity.api` se cerraría el ciclo Identidad → Pedidos → Inventario → Identidad. Los dos puertos
   nuevos (`StockProjection` y `ServiceTokens`) se catalogan en `ContextMapTest` en el paso 2.
8. **Identidad en la entrada.** El gateway valida el JWT y descarta las cabeceras de identidad que lleguen
   de fuera; los clientes entre servicios reenvían el JWT del usuario y cada servicio vuelve a validarlo
   con la misma clave y el mismo emisor (`shop.jwt.issuer`).

**Verificación:** tests de WireMock por adaptador (incluidos lentitud y fallo de red), tests del gateway
(rutas, 401, 429, propagación de errores), ArchUnit por servicio, Spectral y oasdiff por servicio en
`verify-quality.sh --full`, y tests de caracterización en verde a través del gateway.

## Consecuencias

- ✅ Un fallo del catálogo en el checkout se convierte en un 503 explicado y reintentable, no en un 500.
- ✅ El pipeline de la raíz no se mueve; cada servicio nuevo tiene su propio pipeline completo.
- ✅ Desaparecen las excepciones «tabla `stock` desde catalog» y `CatalogStockProjection` del ADR 0014:
  el stock lo publica Inventario, que es su dueño, como hará con eventos en la Sección 39.
- ✅ Solo ordering-service necesita firmar tokens de servicio; no hace falta un flujo de client credentials.
- ❌ La raíz sigue concentrando cinco contextos: Identidad y Exportaciones no se separan en este lab.
- ❌ Pagos y riesgo no se separa: payments-service solo simula la pasarela y el intento de pago
  (`OrderPayments`) sigue en `ordering`. La deuda del mapa de contextos sigue abierta.
- ❌ Identidad implementa un segundo open host service (`inventory.api.ServiceTokens`): las reglas que la
  aíslan (`identity_only_depends_on_the_ordering_open_host`, `IdentityArchitectureTest` y
  `inventory_api_is_only_used_by_ordering_infrastructure`) admiten ese paquete publicado y nada más.
- ❌ Dos interacciones de stock son llamadas provisionales que acoplan en el tiempo a ordering-service
  con catalog-service hasta la Sección 39.
- ❌ El rol `SERVICE` es un token con mucho poder: si se filtra, permite escribir la proyección de stock
  hasta que caduca.
- ❌ El JWT no lleva la versión de sesión de Redis: solo ordering-service comprueba la revocación
  (ADR 0011); catalog-service y payments-service aceptan un token revocado hasta que caduca.
- ❌ Tres pipelines completos más: `--full` tarda bastante más.

## Alternativas

- Mover la raíz a `ordering-service/` (estructura del enunciado): descartada. Obliga a rehacer las
  rutas de todo el loop y no cambia lo que se aprende.
- payments-service como fachada de una pasarela simulada con WireMock en Compose: descartada. Es una
  pieza más sin valor didáctico nuevo.
- Que catalog-service lea el stock de un endpoint interno de Inventario: descartada. catalog-service no
  tiene clave para autenticarse; haría falta un endpoint de client credentials en Identidad y habría
  llamadas en los dos sentidos.
- Dejar `/internal/**` sin autenticación, confiando en la red de Compose: descartada. Cualquier proceso
  de la red podría escribir la proyección.

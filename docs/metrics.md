# Métricas (lab S26)

Contrato de exportación de los cuatro servicios. Los nombres exactos de esta guía salen del scrape
real verificado por `ServiceMetricsContractIT` en cada proyecto; no de supuestos de versión.

## Puerto de gestión

`GET /actuator/health` y `GET /actuator/prometheus` se sirven en el puerto de gestión
(`management.server.port`, 8081 en Compose, no publicado) sin JWT ni Basic. El puerto principal no
sirve métricas y el gateway nunca reenvía `/actuator/**` con token válido (el proxy responde 404).
`/actuator/metrics`, `/actuator/env` y `/actuator/configprops` no se exponen
(`management.endpoints.web.exposure.include=health,prometheus`); sin credenciales en el puerto de
gestión, ordering responde 404 y los demás servicios 401 con challenge.

En los tests de integración el puerto de gestión es aleatorio (`management.server.port=0` en las
propiedades comunes de test de cada servicio); los IT lo leen con `@LocalManagementPort`.

## Identidad de las series

Todas las series llevan la etiqueta común `application`:

| Servicio | Valor |
|---|---|
| raíz (ordering) | `ordering-service` |
| catalog-service | `catalog-service` |
| payments-service | `payments-service` |
| gateway | `gateway` |

En la raíz `spring.application.name` sigue siendo `master-acdc`; la identidad de métricas es
`management.metrics.tags.application=ordering-service` y el panel debe usar esa etiqueta.

## Series técnicas por servicio

| Serie observada | Servicios | Etiquetas relevantes |
|---|---|---|
| `http_server_requests_seconds_{bucket,count,sum}` | los cuatro | `uri` parametrizada, `method`, `status`, `outcome` |
| `http_client_requests_seconds_{bucket,count,sum}` | ordering, payments, gateway | `client_name`, `method`, `status`, `outcome` |
| `resilience4j_circuitbreaker_state` | ordering (`catalog`), payments (`paymentGateway`), gateway (`ordering`, `catalog`, `payments`) | `name` |
| `resilience4j_retry_calls_total` | payments (`paymentGateway`) | `name`, `kind` |
| `hikaricp_connections_active`, `hikaricp_connections_max` | ordering, payments | `pool` |
| `kafka_consumer_fetch_manager_records_lag_max` | ordering, catalog, payments | `client_id` (`consumer-<grupo>-<n>`) |

Los consumidores de Kafka creados a mano en ordering, catalog y payments añaden solo el
`MicrometerConsumerListener`; los de las proyecciones y el resto usan el factory autoconfigurado.
No se crean circuitos, retries ni consumidores para producir métricas.

## Métricas de negocio de ordering

| Nombre | Tipo | Etiquetas propias | Disparador |
|---|---|---|---|
| `shop.orders.paid` | Counter | `method=card` | captura válida aplicada y confirmada, antes de la factura |
| `shop.payments.rejected` | Counter | `method=card`, `reason` | primera transición confirmada a FAILED por un motivo de pago |
| `shop.checkout.duration` | Timer con histograma | `method=card` | primera transición confirmada a COMPLETED o FAILED |
| `shop.outbox.pending` | Gauge | ninguna | suma actual de pendientes locales en cada scrape |

`reason` solo admite `PAYMENT_DECLINED`, `PAYMENT_TIMEOUT`, `PAYMENT_GATEWAY_UNAVAILABLE` o
`PAYMENT_CAPACITY_EXCEEDED`. No se aceptan ids, tokens, datos personales ni textos libres como
etiquetas. Los cuatro meters llevan además la etiqueta común `application`.

La duración se mide desde `checkout_saga.created_at` (instante persistido de creación) hasta el
`Clock` inyectado en la transición terminal; sobrevive a la reconstrucción de la SAGA y a los
reintentos administrativos. `COMPENSATION_STUCK` y los estados intermedios no añaden muestras. Las
observaciones se registran en `afterCommit`: un rollback no publica nada. Son telemetría de proceso,
no un registro contable durable.

## Gauge de pendientes: dueños y composición

Cada contexto cuenta solo sus tablas; un ensamblado técnico en la configuración de Pedidos suma las
contribuciones aprobadas (ADR 0013/0014) para registrar un único gauge:

| Contribución | Tabla y predicado |
|---|---|
| ordering | `outbox_event` con `message IS NOT NULL AND published_at IS NULL` |
| ordering | `checkout_command_outbox` con `published_at IS NULL` |
| billing | `billing_checkout_outbox` con `published_at IS NULL` |
| inventory | `inventory_checkout_outbox` con `published_at IS NULL` |
| inventory | `inventory_stock_outbox` con `published_at IS NULL` |

No cuenta `order_confirmation_outbox` ni `payments.checkout_reply_outbox` (otro proceso). Cada
scrape hace un COUNT por contribución. Si la base falla, el gauge no se presenta como cero.

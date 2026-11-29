# Design

## Context

El relay actual bloquea el outbox durante `CatalogStockProjection.synchronize`; `CatalogStockProjectionJob` pagina productos Mongo y consulta SQL de Inventario, asignando cero al stock ausente. `CatalogOrderAmountCalculator` usa `CatalogPrices` y conserva el importe en reintentos. Véase la propuesta y los ADR 0013, 0014 y 0017.

## Goals / Non-Goals

**Goals:** separación desplegable con contratos y calidad equivalentes, sin cambiar las aserciones existentes. Ninguna llamada HTTP dentro de una transacción de BD.

**Non-Goals:** gateway, payments-service, nuevas políticas comerciales y módulo compartido de contratos.

## Decisions

1. Copiar primero `catalog` y sus tests a `catalog-service/`, proyecto Maven autónomo Spring Boot 4.1.1 / Java 25, wrapper propio y reglas `../config/`. Copiar literalmente las reglas hexagonales aplicables, `CatalogArchitectureTest` y `CatalogMongoArchitectureTest`, incluidos sus `because`; excluir JPA, Flyway y PostgreSQL del servicio. Adaptar solamente fixtures y soporte de tests necesarios. Alternativa: reactor Maven; descartada por independencia de despliegue.
2. El resource server de Catálogo valida firma e issuer con `${shop.services.ordering}/.well-known/jwks.json`, acepta tanto la audiencia de usuario como `catalog-service` al autenticar y declara conversor propio de roles y permisos. Al autorizar, GET interno y rutas autenticadas de usuario exigen la audiencia de usuario; PUT exige audiencia `catalog-service` y rol SERVICE. Un usuario con audiencia normal recibe 403 en PUT y un token de servicio recibe 403 en rutas de usuario. Se conserva lectura pública y `product:write`; el gateway futuro no expone `/internal/**`. JWT revocados pueden seguir siendo válidos hasta su expiración en Catálogo (ADR 0017).
3. `CatalogClient` con `@HttpExchange`, DTOs locales y `@ImportHttpServices(group = "catalog", ...)`; base URL, connect/read timeouts en `spring.http.serviceclient.catalog`. El adaptador reenvía el bearer sin loguearlo. Conserva `OrderAmountCalculator` y traduce ausencia a `PaymentPriceUnavailableException`; fallos de transporte, 5xx y timeout a `CatalogUnavailableException` y ProblemDetail 503 con Retry-After. No recalcular en reintentos con importe fijado. Alternativa: acceder a Mongo de Catálogo, prohibida por ADR 0017.
4. `inventory.api.ServiceTokens`, implementado en `identity.infrastructure.adapters.out.inventory`, emite JWT RS256 de vida corta, sujeto ordering-service, mismo issuer, audiencia `catalog-service` distinta de `shop.jwt.audience` y rol SERVICE; usa `shop.jwt.service-audience` y `shop.jwt.service-token-ttl`. La raíz lo rechaza por audiencia sin conocer el rol. Inventario usa `inventory.api.StockProjection.publish(productIds)` y un adaptador en `inventory.infrastructure.adapters.out.http` que lee stock propio por lotes y envía valores, incluidos ceros para ids solicitados sin saldo; el grupo `catalog-stock` usa token de servicio y el grupo `catalog` reenvía el JWT de usuario. El job conserva `catalog.stock-sync.interval` y la semántica de habilitación y publica todas las filas de stock existentes por lotes. Inventario no borra filas; un producto que nunca tuvo una comienza con `availableStock` cero. Catálogo ignora ids desconocidos.
5. El relay lee pendientes, termina la transacción, publica stock y marca `processed_at` con condición `processed_at is null` en transacción corta. Las carreras permiten envíos duplicados: la operación es idempotente respecto al mismo valor, pero publicaciones concurrentes pueden llegar fuera de orden; reconciliación periódica corrige el último valor, como reconoce `order-payment`. Fallos mantienen la fila pendiente. No mantener locks durante red.
6. La proyección solo actualiza e invalida productos cuyo stock cambió; conserva cacheadas las fichas sin cambios. Desaparece la invalidación forzada tras confirmar o repetir una proyección: una invalidación perdida se corrige por el TTL de L2, hasta 11 minutos. Se mantienen los límites Mongo existentes y la invalidación posterior a escritura. Copiar la infraestructura de tests de Mongo/Redis y token gestor sin usar la infraestructura de BD relacional de la raíz.
7. `workspace.dsl` añade contenedor Catálogo, relaciones HTTP/JWKS, Mongo/Redis y elimina la lectura SQL cruzada. Cada relación identifica fichero real, sin reordenar vistas ni alterar sus claves.

## Reglas de arquitectura

- `catalog` no depende de `ordering`, `inventory`, `pricing` ni `identity`; ningún servicio accede a la persistencia ajena.
- `ordering` accede a Inventario solo por `inventory.api`, al shared kernel `pricing.domain.model` y a Catálogo por adaptador HTTP.
- `inventory` no depende de otros contextos; publica `StockProjection` y `ServiceTokens` en `inventory.api`, e `identity` implementa `ServiceTokens` desde infraestructura.
- Dominios y aplicaciones mantienen fronteras hexagonales; adaptadores no dependen entre sí. Cada servicio ejecuta sus guardianes ArchUnit aplicables; ajustes protegidos los hace una persona.

## Risks / Trade-offs

- [Publicaciones fuera de orden] → reconciliación periódica y tests de convergencia; no prometer orden global.
- [Tiempo de espera y red] → timeouts propios y WireMock con 5xx, reinicio y demora; sin cobro si falla la consulta inicial.
- [JWT de servicio filtrado] → vida corta, alcance mínimo y separación estricta de rutas.
- [Producto sin fila de stock] → comprobar con un test que su disponibilidad inicial es cero.

## Migration Plan

1. Raíz intacta y copia de servicio funcionando por sí sola; verificar ambos proyectos con `--full`.
2. Persona aplica los cambios protegidos necesarios; conectar precios y stock HTTP manteniendo el módulo Catálogo de raíz sin consumidores. Verificar ambos proyectos con `--full` y todos los IT modificados.
3. Persona realiza cambios protegidos restantes; retirar Catálogo y dependencias exclusivas de raíz, actualizar arquitectura y verificar ambos proyectos con `--full`.

Si falla un punto de control, no avanzar. No hay despliegue hasta el paso 3 del lab, con Compose.

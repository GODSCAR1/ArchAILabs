# catalog-service

No modifiques código fuera de este directorio.

Esta regla vale cuando la tarea es de catalog-service. Si la tarea es de la raíz u otro servicio (por
ejemplo, retirar catalog de la raíz o cambiar un cliente que llama a este servicio), manda el
`AGENTS.md` de ese directorio, y entonces lo que no se toca es este directorio salvo que la persona
lo autorice expresamente.

Catálogo es dueño de sus productos en MongoDB y usa Redis para la caché de fichas. No accede a
persistencia de otros servicios ni usa JPA, Flyway o PostgreSQL.

La API pública conserva la búsqueda y ficha de productos y la creación y edición autorizadas por
`product:write`. El contrato interno de precios se implementa en el punto 2 del cambio
`extract-catalog-service`; la escritura interna de stock se retiró en el lab S24 (ADR 0020).

Ejecuta el pipeline desde `catalog-service/`:

```bash
bash ./mvnw -B verify
```

El ciclo `verify` ejecuta Spotless y Checkstyle (fase `validate`), la compilación con Error Prone y
NullAway, Surefire, Failsafe, SpotBugs, PMD y el informe de JaCoCo. El umbral de cobertura solo es
vinculante con `-Dacdc.coverage.gate=true`, que lanza la persona (o `verify-quality.sh --full`); tú
mide con el aviso de `Rule violated` y no cambies el umbral.

## Eventos de Pedidos (ADR 0019, `docs/events.md`)

- Consumir eventos es un adaptador de entrada: `@KafkaListener` solo vive en
  `catalog.infrastructure.adapters.in.messaging`; `catalog.domain` y `catalog.application` nunca
  dependen de Kafka. (verificador: `CatalogKafkaArchitectureTest`)
- El mensaje propio del consumidor no mapea `customerId` ni `customerName`, aunque el evento los
  lleve.
- La proyección es idempotente por `(productId, eventId)`: la comprobación de `appliedEvents` y su
  efecto van en la misma actualización atómica por producto. Nunca apliques un evento dos veces ni
  recortes `appliedEvents`. (verificador: `ProductSalesViewIdempotencyIT` y, en `verify-quality.sh --full`, el
  PIT `pit-sales-view` con `scripts/check-sales-view-mutations.py`: el mutante que quita el filtro de
  `appliedEvents` muere por el test de duplicado y ningún mutante del adaptador sobrevive)
- Los fallos permanentes (JSON inválido, `version` distinta de 1 y `fromStatus` no soportado) no se
  reintentan y van a `ordering.order-events-dlt`; los transitorios se reintentan sin límite, con
  espera exponencial de hasta 30 s y nunca van al topic de fallos (misma política que stock).
  Única excepción de versión: `OrderCheckoutProgressed` v1 y v2 se aceptan y se ignoran sin tocar
  la vista (ADR 0022); cualquier otro tipo con `version` distinta de 1 sigue siendo permanente.
- La consulta de más vendidos lee solo la vista `product_sales_view`: no consulta pedidos ni usa el
  stock para decidir.

## Eventos de stock (ADR 0020, `docs/events.md`)

- `inventory.stock-levels` se consume con un container factory propio, grupo `catalog-service-stock`
  y deserializador propio; no cambies el grupo ni el tipo por defecto del consumidor de Pedidos.
  (verificador: `StockLevelConsumerConfigurationTest`)
- La proyección es idempotente por `stockVersion`, distinta de `appliedEvents` para ventas: un único
  `findAndModify` actualiza `availableStock` y `stockVersion` juntos solo si la versión recibida es
  mayor que la guardada. Un duplicado, un valor viejo o un producto desconocido no crean documento
  ni invalidan caché. (verificador: `CatalogStockProjectionIT`)
- Un campo ausente no es cero: el mensaje usa tipos opcionales y el mapper rechaza los nulos. Un
  tipo desconocido con `version` 1 se ignora; versión no soportada, clave incongruente o rangos
  inválidos son fallos permanentes y van a `inventory.stock-levels-dlt` sin reintentos.
- `stockVersion` es metadato interno: no viaja en la ficha pública ni en el valor cacheado
  `ProductDetail`, y no cambia los índices de MongoDB.
- El PUT `/internal/catalog/stock` ya no existe: la ruta se deniega y la disponibilidad se alimenta
  solo por eventos.

## Contratos y zona protegida de eventos (lab S24 paso 11)

- Los contratos viven en `api/events/` (raíz), que es zona protegida: un tipo o una versión nueva se propone
  como tarea PERSONA con su esquema y su ejemplo; nunca se edita un esquema publicado.
- Los ejemplos de `src/test/resources/events/` son copias exactas de `api/events/`: se copian, no se editan.
  (verificador: "Contratos de eventos" en `verify-quality.sh`)
- La configuración de errores del consumidor (`config/OrderEventsConsumerConfiguration.java`: DLT, reintentos y
  excepciones no reintentables) es zona protegida.
- Un cambio incompatible del contrato HTTP solo pasa si una persona lo acepta en `api/oasdiff-accepted.txt`.
- Plantillas: un consumidor nuevo copia `OrderEventsListener` (traduce con su mapper y llama al puerto de
  aplicación; el mapper rechaza con una excepción no reintentable) y su `*ConsumerIT` (JSON inválido, versión
  no soportada, duplicado, reintento y tipo desconocido).


# catalog-service

No modifiques código fuera de este directorio.

Esta regla vale cuando la tarea es de catalog-service. Si la tarea es de la raíz u otro servicio (por
ejemplo, retirar catalog de la raíz o cambiar un cliente que llama a este servicio), manda el
`AGENTS.md` de ese directorio, y entonces lo que no se toca es este directorio salvo que la persona
lo autorice expresamente.

Catálogo es dueño de sus productos en MongoDB y usa Redis para la caché de fichas. No accede a
persistencia de otros servicios ni usa JPA, Flyway o PostgreSQL.

La API pública conserva la búsqueda y ficha de productos y la creación y edición autorizadas por
`product:write`. Los contratos internos de precios y proyección de stock se implementan en el
punto 2 del cambio `extract-catalog-service`; aún no están disponibles.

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
  recortes `appliedEvents`.
- Los fallos permanentes (JSON inválido, `version` distinta de 1 y `fromStatus` no soportado) no se
  reintentan y van a `ordering.order-events-dlt`; los transitorios se reintentan dos veces.
- La consulta de más vendidos lee solo la vista `product_sales_view`: no consulta pedidos ni usa el
  stock para decidir.

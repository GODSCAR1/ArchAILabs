# Design

## Context

Véase `proposal.md` para motivación y dependencias de sincronización. El diseño concreta recuperación, clasificación de errores y coordinación con las tareas humanas protegidas.

`catalog-service/.../config/OrderEventsConsumerConfiguration.java` construye un único `DefaultErrorHandler` con `FixedBackOff(0L, 2L)` y registra `OrderEventRejectedException` y `StockLevelEventRejectedException` como no reintentables. `StockLevelEventsConsumerConfiguration` recibe ese mismo bean. El recoverer elige `<topic>-dlt` y conserva la partición.

La referencia existente es `ordering/.../config/OrderProjectionsConsumerConfiguration.java`: espera inicial 500 ms, multiplicador 2, máximo 30 s y duración máxima `Long.MAX_VALUE`.

`StockLevelEventsConsumerIT` usa el spy compartido `spiedStock`; `OrderEventsConsumerIT` declara localmente `spiedProductSalesView`. La persona ha acordado trasladar este último a la base común antes del apply.

## Goals / Non-Goals

**Goals:** conservar el registro pendiente durante fallos de infraestructura, probar recuperación después de superar el límite antiguo y mantener clasificación e idempotencia existentes.

**Non-Goals:** crear otro manejador, abstraer una política entre servicios, cambiar mappers, introducir mecanismos de fallos o dependencias nuevas.

## Decisions

### 1. PERSONA: modificar el bean compartido

En `catalog-service/src/main/java/com/codeja/master_acdc/catalog/infrastructure/config/OrderEventsConsumerConfiguration.java`:

- Sustituir import y construcción de `FixedBackOff` por `ExponentialBackOff(500L, 2.0)`.
- Configurar `setMaxInterval(30_000L)` y `setMaxElapsedTime(Long.MAX_VALUE)`, siguiendo la referencia de ordering; retirar `RETRIES`.
- Pasar ese backoff al `DefaultErrorHandler`, conservando recoverer, serializadores, topics y particiones.
- Conservar `addNotRetryableExceptions(OrderEventRejectedException.class, StockLevelEventRejectedException.class)` y la clasificación predeterminada de `DeserializationException`. No clasificar las excepciones de almacenamiento como permanentes ni sustituir el mapa de clasificaciones predeterminado.
- Actualizar el Javadoc: los transitorios nunca agotan intentos para ir al DLT; mantienen pendiente la partición hasta recuperarse.

Esto alcanza ambos consumidores sin modificar sus factories. Un número finito mayor de intentos seguiría perdiendo eventos ante una caída suficientemente larga; duplicar handlers permitiría divergencias.

### 2. PERSONA: spy de ventas común antes del apply

En `catalog-service/src/test/java/com/codeja/master_acdc/IntegrationTest.java`, añadir el import de `ProductSalesView` y `@MockitoSpyBean protected ProductSalesView spiedProductSalesView;`. Retirar de `OrderEventsConsumerIT` el campo local y los imports que queden sin uso. Mantener el nombre para que el test existente use el campo heredado. No añadir configuración a subclases.

Las tareas del agente asumen ambas intervenciones humanas terminadas. Si falta alguna, se detiene el apply antes de modificar código.

### 3. Pruebas de recuperación reproducibles

Reutilizar Kafka y Mongo reales del `IntegrationTest` y los spies de puertos existentes para inyectar el fallo de almacenamiento. Es una simulación sostenida del fallo, no una parada física de Mongo ni una prueba de sus consultas.

Para cada consumidor, mantener el fallo mediante una condición controlada por el test y contar al menos cuatro intentos fallidos del evento concreto. Antes de levantar el fallo, comprobar ausencia de efecto y ausencia de ese registro en su DLT. Enviar un centinela válido a la misma partición y verificar que no se proyecta antes de recuperar el primero. Al liberar el fallo, delegar en el método real y esperar tanto el evento como el centinela; comprobar valores y metadatos exactos, efecto único y ausencia del evento en DLT también después. Stock debe recuperar juntos `availableStock` y `stockVersion`; ventas debe registrar una sola contribución y un único `eventId`.

Usar identificadores únicos, Awaitility y sincronización explícita, sin `Thread.sleep`. Restaurar la condición en `finally` incluso ante una aserción fallida para no dejar el consumidor bloqueado. Ajustar tiempos máximos al backoff real, sin reducirlo para los tests.

Conservar «Fallo transitorio se reintenta y aplica una sola vez», las pruebas de JSON inválido, versión no soportada, estado previo no soportado y rechazos del mapper de stock. Reutilizar las pruebas unitarias de mappers y ampliar la cobertura de consumidor donde falte demostrar envío al DLT y continuación de la partición. Un test finito no demuestra infinitud: complementar los IT con un test unitario del handler que compruebe la secuencia 500, 1000, 2000… hasta 30000 ms, su tope y la ausencia de agotamiento temporal configurado, sin esperas reales.

### 4. Documentación y dependencias

Reemplazar en `catalog-service/AGENTS.md` «los transitorios se reintentan dos veces» por reintentos sin límite, espera exponencial máxima de 30 s y nunca DLT; explicitar que stock comparte la política.

Los deltas conservan completos los requisitos modificados y sustituyen únicamente el escenario de agotamiento. Su base son los changes previos identificados en la propuesta, que la persona sincronizará al archivar, en orden.

## Reglas de arquitectura

- `catalog.domain` y `catalog.application` siguen sin depender de Kafka, Spring ni clientes HTTP.
- Los listeners permanecen en `catalog.infrastructure.adapters.in.messaging` y llaman a puertos de aplicación; no acceden a adaptadores de persistencia.
- No se añade dependencia de código de Catálogo hacia Pedidos o Inventario, ni acceso a su persistencia. La configuración reutiliza la política por equivalencia local, no mediante import de ordering.
- `CatalogKafkaArchitectureTest` y las reglas ArchUnit existentes de catalog-service verifican esas restricciones. No se introducen componentes o relaciones nuevos.

## Risks / Trade-offs

- [Partición detenida durante una caída] → Es deliberado para conservar orden y evento pendiente; el veneno sigue desviándose inmediatamente al DLT.
- [Error permanente sin clasificar] → Puede bloquear indefinidamente; mantener los rechazos explícitos de los mappers y probarlos, sin convertir errores de infraestructura en veneno.
- [Tests contaminados por fallo persistente] → Condición liberada en `finally`, spies comunes y ejecución secuencial de suites de integración.
- [Eventos ya enviados al DLT] → El despliegue no los recupera; su replay queda fuera del cambio.

## Migration Plan

1. Revisar la propuesta y completar las dos intervenciones PERSONA antes del apply.
2. Implementar tests y documentación en catalog-service; ejecutar su `bash ./mvnw -B verify` y después el Verify raíz, nunca en paralelo.
3. Desplegar catalog-service sin migraciones de datos ni cambios de contratos. La recuperación conserva offsets pendientes y reglas de idempotencia.
4. Un rollback del handler restaura el riesgo de mandar transitorios al DLT; no usarlo como solución a una caída de Mongo.
5. La persona sincroniza y archiva los dos changes base antes que este.

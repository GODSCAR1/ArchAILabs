# Laboratorio: publicando eventos de dominio a Kafka y consumiéndolos para actualizar el read model de CQRS

> Enunciado del lab S24 (sección 39 del máster, "Apache Kafka y Arquitectura Orientada a Eventos"), copiado tal cual
> para que el agente lo lea. Las adaptaciones a este repo van en las propuestas de OpenSpec y en `docs/lab-s24.md`.

En este laboratorio vas a sustituir la comunicación provisional entre servicios por eventos de verdad. ordering-service publicará en Kafka los eventos de dominio de sus pedidos a través del outbox, y catalog-service los consumirá para mantener un modelo de lectura: una vista de ventas y disponibilidad por producto que nadie escribe a mano, porque se deriva por completo de los eventos. Al terminar podrás parar el catálogo, seguir confirmando pedidos, volver a arrancarlo y ver cómo se pone al día solo; y podrás borrar la vista entera y reconstruirla desde el topic con el mismo resultado.

## Contexto

Tras el laboratorio de la Sección 35 tienes tres servicios detrás de un gateway y, tras el de la Sección 36, las consultas de pedidos se sirven desde MongoDB con proyecciones que leen el outbox de ordering-service. Cuando un pedido se confirma, ordering-service guarda un OrderConfirmed en outbox_event y un relay lo entrega a catalog-service con una llamada HTTP provisional. Funciona, pero acopla la disponibilidad de los dos servicios y obliga a ordering a conocer a cada interesado.

La vista que vas a construir (product_sales_view, en MongoDB) responde a consultas como los más vendidos de la semana o cuántas unidades quedan disponibles sin tocar las tablas de pedidos. Es un read model como los de la Sección 36, con una diferencia: vive en otro servicio, así que no puede leer el outbox de ordering. Necesita que los eventos salgan del servicio, y para eso está Kafka. Al final del laboratorio moverás también a Kafka las proyecciones de CQRS de ordering-service.

## Objetivos

- Levantar Kafka en local y declarar los topics del proyecto.
- Definir el contrato de los eventos de pedidos con JSON Schema y ejemplos.
- Publicar los eventos del outbox en Kafka con clave, espera de confirmación y sin pérdidas.
- Consumirlos en un adaptador de entrada y proyectarlos sobre un modelo de lectura.
- Manejar mensajes inválidos con dead letter topic sin bloquear la partición.
- Hacer el consumidor idempotente y demostrarlo reconstruyendo la vista desde cero.

## Requisitos previos

- Lecciones 1 a 4 de esta sección.
- Laboratorio de la Sección 35 terminado: tres servicios, gateway y docker-compose.yaml.
- Laboratorio de la Sección 36 terminado: proyecciones order-summaries y order-details alimentadas desde el outbox.
- Outbox de la Sección 15 funcionando en ordering-service.
- Suite de integración con Testcontainers (Sección 26) en verde.

## Pasos

### 1. Kafka y los topics

Añade a docker-compose.yaml el servicio kafka de la lección 1 (apache/kafka:4.2.1, con los dos listeners). Los servicios en contenedores se conectan a kafka:19092; los que ejecutas desde el IDE, a localhost:9092.

Crea docs/events.md con la tabla de topics y declara cada uno como bean NewTopic en el servicio que lo produce:

| Topic | Clave | Productor | Consumidores | Tipos |
|---|---|---|---|---|
| ordering.order-events | orderId | ordering-service | catalog-service, proyecciones de ordering-service | OrderPlaced, OrderConfirmed, OrderCancelled |
| ordering.order-events-dlt | orderId | catalog-service | Operación | Los que no se pudieron procesar |

Comprueba con kafka-topics.sh --describe que existen con 6 particiones.

### 2. El contrato

En ordering-service/api/events/, escribe el JSON Schema y un ejemplo de cada tipo, con el sobre común (eventId, type, version, occurredAt, orderId, payload). OrderConfirmed y OrderCancelled llevan las líneas (sku, quantity): catalog debe poder actuar sin llamar a ordering.

Añade en ordering-service el test de contrato del productor: cada evento de integración, serializado, valida contra su esquema, y todos los ejemplos siguen validando.

### 3. El productor: del outbox a Kafka

- Con una migración nueva de Flyway, añade a outbox_event la columna event_id uuid not null (con valor por defecto para las filas existentes). OutboxOrderEventPublisher la rellena con el identificador del evento de dominio y guarda en payload el evento de integración ya traducido.
- Sustituye el relay HTTP por OutboxKafkaRelay en adapter.out.messaging: reclama pendientes con SKIP LOCKED, envía con el orderId como clave, espera la confirmación y marca como procesado.
- Configura el productor: acks: all, JacksonJsonSerializer, sin cabeceras de tipo.

Tests de integración (PostgreSQL y Kafka con Testcontainers), consumiendo con un KafkaConsumer de prueba:

| Test | Resultado esperado |
|---|---|
| Confirmar un pedido | Un registro en ordering.order-events con clave orderId y JSON válido contra el esquema |
| El guardado del pedido falla (fuerza una excepción tras save) | Ningún registro en el topic |
| Tres eventos del mismo pedido | Misma partición y en orden |
| Kafka no disponible durante el relay | El evento sigue pendiente en el outbox y se publica cuando Kafka vuelve |

### 4. El consumidor y el modelo de lectura

En catalog-service:

- Un puerto de entrada ProjectOrderEvent con un comando propio del núcleo, y un puerto de salida ProductSalesView con operaciones de negocio (recordSale, revertSale).
- OrderEventsListener en adapter.in.messaging: deserializa a su propia clase OrderEventMessage, traduce y llama al puerto. Ignora los tipos que no conoce.
- El adaptador de MongoDB de ProductSalesView, con un documento por producto:

```json
{
  "sku": "SKU-1",
  "unitsSold": 42,
  "reserved": 3,
  "lastOrderAt": "2026-11-11T10:15:30Z",
  "appliedEvents": ["0b8f6c1e-6f0a-4f43-9d0c-2a1f4f1f6a55"]
}
```

- Un endpoint de consulta, GET /api/products/best-sellers, que lee solo de la vista.

OrderConfirmed suma unidades vendidas; OrderCancelled las resta. Copia los ejemplos de ordering-service/api/events/ a los recursos de test de catalog-service y escribe el test de contrato del consumidor, incluido un ejemplo con campos de más y un tipo desconocido.

### 5. Errores

Configura ErrorHandlingDeserializer, un DefaultErrorHandler con dos reintentos y DeadLetterPublishingRecoverer, y marca como no reintentables los fallos permanentes. Tests:

| Test | Resultado esperado |
|---|---|
| JSON inválido seguido de un evento válido | El inválido acaba en ordering.order-events-dlt; el válido se proyecta |
| version: 99 | Al DLT sin reintentos |
| MongoDB falla en el primer intento | Se proyecta tras el reintento, una sola vez |
| Tipo OrderRefunded (desconocido) | Se ignora; nada en el DLT |

### 6. Idempotencia

Haz atómicos la comprobación y el efecto en la actualización del documento (lección 4) y demuéstralo:

- El mismo evento enviado dos veces: unitsSold sube una vez. El test espera a que se hayan consumido los dos registros antes de comprobar.
- El mismo evento procesado desde dos hilos a la vez: un solo efecto.
- Ejecuta PIT (Sección 25) sobre el adaptador de la vista: el mutante que elimina la condición de appliedEvents debe morir.

### 7. Reconstruye la vista desde cero

Esta es la prueba que distingue un log de una cola:

1. Con el sistema en marcha, genera unos cuantos pedidos (confirmados y cancelados) y exporta la colección product_sales_view.
2. Para catalog-service y borra la colección.
3. Mueve el grupo al principio del topic:

   ```bash
   docker compose exec kafka /opt/kafka/bin/kafka-consumer-groups.sh --bootstrap-server localhost:9092 \
     --group catalog-service --topic ordering.order-events --reset-offsets --to-earliest --execute
   ```

4. Arranca catalog-service, espera a que el lag del grupo sea 0 y compara la colección con la exportada: deben ser idénticas (salvo appliedEvents, si lo acotas).
5. Repite sin borrar la colección: como el consumidor es idempotente, reprocesar todo el topic no cambia nada. Anota en docs/lab-s24.md los dos resultados y el tiempo de reconstrucción.

### 8. Retira la llamada provisional

Elimina el relay HTTP y el endpoint interno de catalog-service que lo recibía. Comprueba de punta a punta, a través del gateway:

1. Para catalog-service. Confirma tres pedidos: ordering-service responde con normalidad.
2. Mira el lag del grupo catalog-service con kafka-consumer-groups.sh --describe: 3.
3. Arranca catalog-service: el lag baja a 0 y GET /api/products/best-sellers refleja los tres pedidos.
4. Mata ordering-service justo después de confirmar un pedido y antes de que pase el relay: al reiniciar, el evento se publica.

### 9. Las proyecciones de CQRS, por Kafka

En la Sección 36 las proyecciones de ordering-service leían el outbox con su propio punto de control. Ahora que los eventos están en el topic, cámbialas de transporte sin tocar los proyectores:

- Sustituye cada runner de adapter.in.projection por un @KafkaListener en adapter.in.messaging, con su propio grupo de consumidores (order-summary-projector, order-detail-projector). El listener solo elige el método del proyector, como hacía el runner.
- Deja que cada grupo empiece desde el principio del topic (auto-offset-reset: earliest): el filtro por versión hace que reaplicar eventos ya proyectados sea inofensivo. Comprueba que las vistas no cambian.
- Reutiliza el manejador de errores del paso 5: un evento que no se puede deserializar va al DLT y no bloquea la partición. La tabla projection_failure ya no hace falta.
- Repite la reconstrucción del laboratorio de la Sección 36 con las herramientas de Kafka: para el servicio, vacía order_details y mueve el grupo order-detail-projector al principio con --reset-offsets --to-earliest --execute. Comprueba antes la retención del topic: con la de por defecto (siete días) los eventos antiguos ya no están; decide si usas retention.ms=-1 en este topic o sigues reconstruyendo desde el outbox, y anótalo en docs/lab-s24.md.
- Retira con una migración projection_checkpoint y el margen de antigüedad al leer el outbox: ahora el orden por pedido lo da la partición.

Los tests de duplicado, desorden, parada y reconstrucción de la Sección 36 tienen que seguir pasando sin cambios en los proyectores.

### 10. Un evento nuevo, con un agente

Pide a un agente, trabajando primero en ordering-service y después en catalog-service:

> Publica el evento OrderRefunded (versión 1) cuando se reembolsa un pedido, siguiendo docs/events.md y las reglas de eventos de AGENTS.md. Después, en catalog-service, proyéctalo en product_sales_view restando las unidades reembolsadas. Ejecuta ./verify-quality.sh --full en cada servicio.

Revisa: ¿creó el esquema y el ejemplo nuevos sin tocar los existentes? ¿Tradujo el evento de dominio en el adaptador? ¿El consumidor nuevo es idempotente y tiene su test de duplicado? ¿Actualizó la tabla de docs/events.md? Anota en docs/lab-s24.md qué detectó Verify y qué tuviste que corregir tú.

### 11. Protege el loop

| Capa | Qué añades |
|---|---|
| Guide | docs/events.md; reglas de eventos, listeners e idempotencia en el AGENTS.md de cada servicio; listener y relay como plantillas |
| Verify (tests) | Tests de Testcontainers de productor y consumidores (catalog-service y proyecciones de ordering-service): clave, orden, DLT, reintento, duplicado y concurrencia |
| Verify (contratos) | Tests de esquema del productor y de ejemplos del consumidor |
| Verify (arquitectura) | ArchUnit: KafkaTemplate solo en adapter.out.messaging, @KafkaListener solo en adapter.in.messaging, núcleo sin dependencias de Kafka |
| Verify (zona protegida) | api/events/ y la configuración del manejador de errores |

## Criterios de evaluación

| Criterio | Peso |
|---|---|
| Contratos con JSON Schema, ejemplos y tests en productor y consumidor | 15% |
| Productor desde el outbox: clave, confirmación, sin pérdidas ni eventos de pedidos no guardados | 20% |
| Consumidor como adaptador de entrada y modelo de lectura consultable | 15% |
| Manejo de errores con DLT sin bloquear la partición | 15% |
| Idempotencia demostrada con duplicados, concurrencia y PIT | 20% |
| Reconstrucción de las vistas desde el topic con resultado idéntico, incluidas las proyecciones de CQRS | 10% |
| Paso con agente y análisis | 5% |

## Pistas

- Si el consumidor no recibe nada, comprueba auto-offset-reset: earliest y que el group-id no se reutiliza de una prueba anterior con offsets ya confirmados.
- Si un servicio en un contenedor no conecta con Kafka y desde tu máquina sí, revisa KAFKA_ADVERTISED_LISTENERS y que el servicio usa kafka:19092.
- Si el consumidor entra en un bucle de errores de deserialización, falta ErrorHandlingDeserializer o su propiedad spring.deserializer.value.delegate.class.
- Si aparece un error de clase no encontrada con un nombre de ordering, el productor sigue enviando cabeceras de tipo o el consumidor las sigue usando.
- Si --reset-offsets falla, el grupo tiene miembros activos: para el servicio antes.
- Si el test de duplicado pasa incluso sin la condición de idempotencia, no está esperando a que se consuma el segundo registro.
- Si la vista reconstruida no coincide, busca un efecto que dependa de la hora actual o del orden entre pedidos distintos en lugar de los datos del evento.

## Referencias

- Spring for Apache Kafka · Documentación de referencia
- Spring Boot · Testcontainers y service connections
- Testcontainers · Kafka module
- Apache Kafka · Operaciones: gestión de consumer groups
- Chris Richardson · Transactional Outbox pattern
- Martin Fowler · CQRS

# Design

## Context

Ver `proposal.md` para la motivación y `specs/order-events-contract/spec.md` para el contrato.

Evidencias revisadas:

- La raíz es ordering-service (ADR 0017). `compose.yaml` levanta el stack completo sin exponer infraestructura; `compose.local.yaml` añade puertos en loopback.
- `pom.xml` usa Spring Boot 4.1.1 y Jackson 3; no declara Kafka ni un validador JSON Schema. La ventana protegida está cerrada.
- `IntegrationTest` importa `TestcontainersConfiguration`: un único contexto comparte los contenedores, con bloqueo entre procesos. Esta configuración ya declara beans `@ServiceConnection`; se ampliará aquí para Kafka, sin configuración propia en el IT nuevo.
- `OrderEventsAdapter` escribe `outbox_event`; además conserva el outbox de confirmación y los eventos Spring de cancelación. `OrderEventMapper` usa JSON plano con tipos `order.*.v1`, no el sobre de integración propuesto.
- `OrderProjectionEvent` necesita cabecera, estado, snapshot opcional e importe opcional. El snapshot conserva cliente, nombres, fecha, líneas y marca `imported`. `OrderProjectionMongoMapper` usa esos datos sin enriquecimiento externo.
- `DailySalesProjector` reconoce exactamente `order.confirmed.v1` y necesita un importe representable como decimal de hasta 17 dígitos enteros y 2 decimales.
- `OrderConfirmed` conserva `productIds`, pero no cantidades. El evento de dominio y las confirmaciones antiguas pueden carecer de importe. No se puede usar su serialización directa como contrato de integración.
- El ADR 0018 y las specs `order-read-models` y `daily-sales` admiten importaciones e incidencias por confirmaciones históricas incompletas. La persona confirmó que su migración queda pendiente antes del paso 9.

No se redefine ninguna política de los hotspots abiertos: el contrato describe la forma de los eventos y el vocabulario de estados; las reglas de cancelación, reembolso y demás transiciones siguen siendo responsabilidad del agregado.

## Goals / Non-Goals

**Goals:** fijar un contrato externo autosuficiente para los cinco tipos y hacer comprobables los ejemplos, los endpoints del broker y la declaración del topic. Mantener separadas versión del contrato, versión del agregado e identidad del evento.

**Non-Goals:** ejecutar la adaptación entre dominio, outbox y Kafka o entre Kafka y proyecciones; compartir DTO Java entre servicios; añadir un validador propio o Schema Registry. El test de archivos sigue siendo unitario; el test del topic sí usa Kafka real.

## Decisions

### 1. Broker local y administración desde ordering

- Imagen `apache/kafka:4.2.1`, un nodo KRaft con roles broker/controller para desarrollo, almacenamiento persistente en volumen propio.
- Dos listeners de clientes: `INTERNAL` en `:19092`, anunciado como `kafka:19092`; `EXTERNAL` en `:9092`, anunciado como `localhost:9092`. Añadir el listener de controller KRaft separado, por ejemplo `:19093`, sin publicarlo. Inter-broker usa INTERNAL; los protocolos del laboratorio son PLAINTEXT.
- Base sin `ports`; el override publica `127.0.0.1:9092:9092`. Healthcheck con las herramientas de `/opt/kafka/bin/` contra INTERNAL. Desactivar autocreación de topics para que un nombre equivocado no cree un topic con valores por defecto.
- Configurar `SPRING_KAFKA_BOOTSTRAP_SERVERS=kafka:19092` en ordering-service y dependencia de salud del broker. Documentar `SPRING_KAFKA_BOOTSTRAP_SERVERS=localhost:9092` para el IDE. Catalog recibirá configuración cuando implemente su consumidor; gateway y payments no son clientes de este topic.
- Nuevo `OrderEventsKafkaConfiguration` en `ordering.infrastructure.config`. Un bean `NewTopic` declara seis particiones, factor de réplica 1 local, `retention.ms=-1`, `retention.bytes=-1` y `cleanup.policy=delete`. La base común de integración proporciona Kafka real a todos los tests de contexto; no hace falta un interruptor adicional para la declaración.
- Usar autoconfiguración de KafkaAdmin; no crear el topic mediante un servicio init alternativo ni añadir productores/listeners vacíos. Una prueba unitaria inspecciona el bean y un IT comprueba el topic en Kafka al arrancar el contexto.
- El arranque Compose y sus dos listeners son aceptación operativa manual fuera de los escenarios de la spec, por decisión expresa de la persona. Ella registra los comandos y resultados en `docs/lab-s24.md`; no se atribuye esa cobertura al contenedor de JUnit.

El factor de réplica 1 es una limitación local, no una garantía de disponibilidad para producción. `retention.ms=-1` solo no basta si se configura retención por tamaño; se fijan ambas retenciones y se evita compactación para conservar transiciones antiguas del mismo pedido.

### 2. Cinco esquemas autónomos y ejemplos versionados

Diez archivos en la raíz `api/events/`, sin directorio `ordering-service/` adicional:

| Tipo de integración | Esquema | Ejemplo | Tipo que recibirá el proyector en el paso 9 |
|---|---|---|---|
| OrderPlaced | `order-placed.v1.schema.json` | `order-placed.v1.example.json` | `order.placed.v1` |
| OrderPaymentStarted | `order-payment-started.v1.schema.json` | `order-payment-started.v1.example.json` | `order.payment-started.v1` |
| OrderPaymentAbandoned | `order-payment-abandoned.v1.schema.json` | `order-payment-abandoned.v1.example.json` | `order.payment-abandoned.v1` |
| OrderConfirmed | `order-confirmed.v1.schema.json` | `order-confirmed.v1.example.json` | `order.confirmed.v1` |
| OrderCancelled | `order-cancelled.v1.schema.json` | `order-cancelled.v1.example.json` | `order.cancelled.v1` |

JSON Schema draft 2020-12, cada esquema autocontenido, con `$id` estable distinto y `$defs` locales si evita repetir líneas dentro del mismo esquema. No añadir un sexto esquema compartido ni referencias remotas: cada par se podrá copiar al consumidor sin un mecanismo de distribución adicional.

Sobre obligatorio:

| Campo | Restricción / significado |
|---|---|
| `eventId` | String UUID; identidad estable del evento, a conservar en reintentos/replay cuando exista el productor. No inventar un id nuevo en cada envío. |
| `type` | `const` con el nombre de integración de la tabla, no nombre de clase completo. |
| `version` | Entero `const: 1`; versión del contrato. |
| `occurredAt` | String `format: date-time`; instante del hecho, con zona. |
| `orderId` | String UUID; futura clave Kafka. |
| `aggregateVersion` | Entero de 1 a 2147483647; creación `const: 1`, transiciones mínimo 2. |
| `payload` | Objeto con los campos específicos de abajo. |

Los objetos admiten propiedades adicionales, incluidos payload y líneas. No se añade `additionalProperties: false`: bloquearía evolución aditiva. Las propiedades requeridas y su nulabilidad son explícitas. Un cambio incompatible exige otra versión, no modificar silenciosamente v1.

### 3. Payloads y correspondencia con las proyecciones

| Tipo | Propiedades requeridas del payload |
|---|---|
| OrderPlaced | `customerId` UUID; `customerName` string o null; `placedAt` date-time; `lines` no vacío con `productId` UUID, `quantity` entero entre 1 y 2147483647 y `productName` string o null. |
| OrderPaymentStarted | `fromStatus` en el enum completo de estados, `toStatus: PAYING`. |
| OrderPaymentAbandoned | `fromStatus` en el enum completo de estados, `toStatus: PENDING`. |
| OrderConfirmed | `fromStatus` en el enum completo de estados, `toStatus: PAID`, `lines` no vacío con `productId` y `quantity`, `fixedAmount` number, mínimo 0, máximo 99999999999999999.99 y `multipleOf: 0.01`. |
| OrderCancelled | `fromStatus` en el enum completo de estados, `toStatus: CANCELLED`, `lines` no vacío con `productId` y `quantity`. |

En las cuatro transiciones, `fromStatus` es un string cuyo enum contiene todos los valores actuales de `OrderStatus`: `PENDING`, `PAYING`, `PAID`, `SHIPPED`, `CANCELLED` y `REFUNDED`. `toStatus` usa el `const` correspondiente al tipo y `aggregateVersion` sigue siendo entero mayor que 1. No restringir parejas origen/destino mediante `if/then`, `oneOf` ni listas de orígenes por evento. Una cancelación desde PAYING valida su forma, aunque el agregado actual no permita ejecutarla.

Incluir en las reglas de evolución de `docs/events.md`: «El esquema valida la forma del evento; el agregado decide qué transiciones permite. Restringir los orígenes por tipo duplicaría la máquina de estados y podría romper consumidores cuando cambien las reglas del dominio». El enum define el vocabulario conocido del contrato: añadir estados nuevos requiere revisar su evolución; permitir nuevas transiciones entre estados ya conocidos no exige modificar los esquemas.

No publicar `sku`, `productIds` redundante, datos de intentos de pago, credenciales ni detalles de persistencia. Los ejemplos contienen datos ficticios y valores fijos, no datos reales.

La adaptación futura, no implementada aquí, tendrá esta correspondencia:

| Entrada de `OrderProjectionEvent` | Fuente de integración |
|---|---|
| `header.type` | Traducción explícita de los cinco tipos de la tabla anterior. Es necesaria para `DailySalesProjector`. |
| `header.orderId`, `aggregateVersion`, `occurredAt` | Campos homónimos del sobre, sin reinterpretar `version` ni usar offsets. |
| `status` | PENDING para creación; `payload.toStatus` para transiciones. |
| `snapshot` | Solo creación: cliente, nombres, `placedAt`, líneas; `imported=false` derivado, sin exponerlo en el contrato nuevo. |
| `fixedAmount` | Decimal exacto de la confirmación, convertido a representación decimal para el puerto; ausente en los otros tipos. |

Los nombres null son válidos y conservan las reglas de `catalogAvailable`. `placedAt` debe coincidir como instante con `occurredAt`; no se impone que sus strings tengan idéntica representación. No se permiten productos duplicados en las líneas. Estas dos relaciones entre valores no las expresa JSON Schema estándar: comprobarlas con aserciones pequeñas sobre los ejemplos, sin crear un validador general. El productor real deberá garantizarlas en su siguiente change.

No se modifican `OrderEventMapper`, `OrderProjectionPayloadMapper`, `OrderProjectionEvent` ni los proyectores. La nueva `type` externa no renombra el historial existente. Exigir `fixedAmount` en nuevas confirmaciones de integración no endurece los lectores históricos ni elimina su incidencia `missing-confirmed-amount`.

### 4. Decisión humana de privacidad: ADR nuevo

La persona autorizó incluir los datos necesarios para reconstruir las vistas. En apply, crear `docs/adr/0019-datos-personales-en-eventos-de-pedidos.md` y actualizar el índice, comprobando primero que 0019 sigue libre; si cambia, acordar la nueva ruta y su autorización.

El ADR registrará:

- `ordering.order-events` contiene `customerId` y `customerName` con `retention.ms=-1`; el motivo es reproducir el snapshot y la propiedad del pedido sin cambiar el resultado de los proyectores del ADR 0018.
- Solo los consumidores internos de resumen y detalle de ordering usan esos campos. Ventas diarias necesita `occurredAt`, `orderId` e importe, no nombres de cliente.
- El futuro `OrderEventMessage` de catalog no mapea los campos personales. Esto limita uso, pero no impide que un consumidor autorizado del topic reciba sus bytes: no es aislamiento por campo.
- Kafka no ofrece borrado selectivo de un mensaje concreto; retención, borrado de rangos y compactación no resuelven ese requisito de eliminación individual.
- Alternativas de producción: topic interno con snapshots separado del contrato público sin datos personales, o cifrar los datos personales y destruir las claves correspondientes (crypto-shredding). Son alternativas documentadas, no implementaciones de este change; requieren concretar acceso y ciclo de vida de claves.

`docs/events.md` enlaza el ADR, clasifica los dos campos personales y lista quién usa cada dato. La tabla principal tiene solo el topic de ordering y sus cinco tipos, consumidores catalog y proyecciones internas marcados como futuros. El DLT se menciona como responsabilidad pendiente de catalog, sin declararlo aquí.

### 5. Tests de archivos, no serialización prematura

- Añadir soporte Kafka mediante el starter compatible con Boot 4.1.1, `org.testcontainers:testcontainers-kafka` en test con la versión gestionada por Boot, y `com.networknt:json-schema-validator` solo en test, en su línea compatible con Jackson 3. Fijar la versión estable concreta del validador durante la revisión del cambio mínimo de `pom.xml`; no añadir otra pila de serialización ni dependencias a otros servicios.
- `OrderEventsContractTest` en `ordering.infrastructure.adapters.out.events`, sin Spring ni infraestructura, lee los archivos originales de `api/events/`; no mantiene copias de los ejemplos en test.
- Verificar que los cinco tipos esperados tienen exactamente su par, que no hay archivos huérfanos, que los esquemas son válidos para el metaschema y que cada ejemplo valida. Resolver todo localmente; activar aserciones de formatos UUID/date-time.
- Validaciones negativas derivadas de ejemplos: campos obligatorios, tipo/version incorrectos, límites de versión/cantidad, origen desconocido, destino distinto al fijado por el tipo, líneas vacías e importes inválidos. No probar reglas de la máquina de estados ni efectos sobre pedidos o stock en la validación del contrato. Incluir importe cero y límites decimales usando precisión decimal, no double.
- Positivos adicionales: nombres null, cada uno de los seis orígenes conocidos para cada tipo de transición (incluida cancelación desde PAYING), campos desconocidos en cada nivel y versión contractual 1 con versión de agregado 5. Los escenarios de estados se llaman `Estados de origen independientes de la transición` y `Forma de transición incompatible se rechaza`.
- Aserciones directas sobre los ejemplos: fechas equivalentes, productos distintos, ausencia de `sku`, marcadores de datos personales en las descripciones de los esquemas. No añadir un mapper de integración solo para probarlo.
- `OrderEventsKafkaConfigurationTest`, sin broker, inspecciona nombre, particiones, réplica y configuración del bean. Cubre `Declaración exclusiva del topic del productor`.
- Ampliar `TestcontainersConfiguration` con `org.testcontainers.kafka.KafkaContainer`, imagen `apache/kafka:4.2.1`, `@ServiceConnection` y el mismo ciclo de vida/reutilización que los demás contenedores. Respetar el lock compartido. No modificar limpieza de datos: esta entrega solo inspecciona el topic y no publica registros.
- `OrderEventsKafkaIT` en `ordering.infrastructure.config` extiende `IntegrationTest`, sin imports, propiedades, perfiles, contenedores ni mocks propios. Obtiene la conexión común y usa un AdminClient real, cerrado al terminar, para `describeTopics` y `describeConfigs` con espera acotada. Comprueba seis particiones, `retention.ms=-1`, `retention.bytes=-1` y ausencia de compactación al arrancar el contexto. No crea el topic desde el test ni modifica sus parámetros, lo que ocultaría un fallo de la configuración del productor.
- `OrderEventsContractDocumentationTest`, unitario, contrasta los tipos y campos de los esquemas con `docs/events.md`, comprueba el ADR enlazado y sus compromisos de datos personales/retención, y la matriz de proyección y sus pendientes. No necesita ejecutar consumidores futuros ni marcar como probada su implementación.
- Usar `should_<comportamiento>_when_<condición>` y `@DisplayName` con los nombres exactos de todos los escenarios de la spec, incluidos los dos documentales. Las pruebas operacionales de Compose no son escenarios de la spec. No hay excepción a `openspec/config.yaml` ni modificación de verificadores.

### Reglas de arquitectura

- ADR 0013: no se amplía el shared kernel ni se comparten DTO de negocio; Catálogo no importa clases de ordering. `ContextMapTest` y `ModuleBoundariesTest` conservan sus dependencias actuales.
- ADR 0014: no se añaden puertos entre contextos ni acceso a su persistencia; `TableOwnershipTest` sigue protegiendo la propiedad de datos. El contrato JSON prepara la integración por eventos, sin activarla todavía.
- ADR 0012: Kafka queda en `ordering.infrastructure.config`; domain/application no importan Spring, Kafka ni validadores. Se ejecutan `domain_is_free_of_frameworks`, `application_is_free_of_frameworks` y reglas de dependencias existentes, sin modificarlas.
- ADR 0018: readmodel sigue usando los puertos de aplicación; `OrderingReadModelArchitectureTest` conserva sus fronteras. No se traslada lógica al listener ni se altera el criterio de versión.
- En `workspace.dsl`, añadir Kafka y la relación de administración desde ordering respaldada por la nueva configuración; citar `compose.yaml` y el fichero Java. No dibujar publicación/consumo como activos. Conservar claves de vistas y orden existente; regenerar diagramas por export.

## Risks / Trade-offs

- [Datos personales retenidos indefinidamente] → Decisión humana explícita en el ADR y campos clasificados; alternativas de producción documentadas. No afirmar que ignorarlos en catalog impide su acceso.
- [Histórico incompleto para el contrato nuevo] → Importados, reembolsos, confirmaciones sin importe y cantidades ausentes necesitan estrategia antes del replay del paso 9. No fabricar fechas, nombres, cantidades o importes.
- [Contrato todavía no conectado al dominio] → El siguiente change debe obtener cantidades de confirmación e identidad estable del evento en el productor y probar serialización real/atomicidad. Estos tests solo prueban esquemas y ejemplos.
- [Retención ilimitada y réplica local única] → Documentar crecimiento de disco y ausencia de redundancia; no presentar esta configuración como despliegue productivo.
- [Kafka amplía el coste de la integración] → Un solo contenedor en la base común, reutilizado y serializado por el lock existente; ejecutar el IT nuevo y comprobar el arranque de la suite compartida sin crear contextos adicionales.
- [Archivos protegidos] → No editar `pom.xml`, `docs/adr/` ni `TestcontainersConfiguration.java` hasta autorización exacta/ventana de la persona. La ampliación de esta última está planificada a petición humana; no relajar sus reglas ni alterar otros guardianes, `application*` o verificadores.
- [Docker no responde en esta sesión] → Las comprobaciones de listeners, topic, diagramas e integración requieren recuperarlo; dejar resultado real, nunca sustituir esas pruebas por mocks.

## Migration Plan

1. Revisión humana de artefactos; abrir las rutas protegidas mínimas (`pom.xml`, nuevo ADR e índice, `src/test/java/com/codeja/master_acdc/TestcontainersConfiguration.java`) antes de apply.
2. Documentar la decisión, añadir contratos y tests, infraestructura local y declaración del topic. No migrar datos ni cambiar outboxes.
3. Ejecutar tests unitarios específicos y `OrderEventsKafkaIT` con Kafka real en la base común. La persona inicia además Kafka y ordering en Compose con las variables de entorno del proyecto, sin leer `.env` (`COMPOSE_DISABLE_ENV_FILE=1`).
4. Comprobar la configuración base y el override con `docker compose config`; describir topic/configuración desde la red Compose con `/opt/kafka/bin/kafka-topics.sh --bootstrap-server kafka:19092 --describe --topic ordering.order-events` y `kafka-configs.sh --describe --entity-type topics --entity-name ordering.order-events`. Repetir la consulta de metadatos desde el host contra `localhost:9092` con un cliente local; una consulta desde dentro del contenedor no demuestra conectividad IDE.
5. La persona registra en `docs/lab-s24.md` las comprobaciones operativas de Compose y listeners; puede comprobar también conservación del topic al reiniciar ordering. No producir eventos reales como parte de esta entrega.
6. Validar Structurizr y regenerar diagramas; ejecutar Verify y actualizar graphify tras modificar código. La persona revisa los diffs protegidos y cierra la ventana.
7. Rollback: revertir configuración/starter/declaración de esta entrega, conservando volumen y topic. Los comandos, relay HTTP y proyectores existentes siguen con su transporte anterior; no borrar datos ni usar `down -v`.

Antes de la migración completa del paso 9 se necesita otro change para los eventos históricos excluidos y su replay. Esta condición ya fue aceptada; no es una decisión de implementación pendiente de este contrato.

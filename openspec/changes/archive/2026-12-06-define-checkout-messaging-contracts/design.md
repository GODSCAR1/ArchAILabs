# Design

## Context

Motivación y alcance: [proposal.md](proposal.md). Referencias leídas: `docs/lab-s22-enunciado.md`, adaptaciones y lección 2; ADR 0021 completo; `docs/events.md` completo; `CheckoutCommand`, `CheckoutReply`, `CheckoutFailureReason` y `CheckoutSaga`.

Situación observada:

- `CheckoutCommand` contiene cuatro comandos remotos y tres locales. Sus respuestas solo llevan sagaId, salvo StockRejected, que añade motivo. `CheckoutFailureReason` tiene cinco valores.
- `CheckoutData` valida total no negativo, no su escala ni precisión. No se modifica: el límite de transporte se valida en la futura frontera que construya CapturePayment.
- `OrderStatus` tiene seis estados. `OrderProjectionEventMapper` y el mapper de Catálogo ignoran tipos desconocidos.
- Catálogo convierte OrderPlaced en RESERVE, OrderConfirmed en SELL y cancelaciones pendientes en RELEASE. Esa reserva es una métrica de `product_sales_view`, no stock físico.
- `OrderSummaryProjector` y `OrderDetailProjector` ya conservan estado/version con filtro de versión; detalle añade historia con `$addToSet`. `DailySalesProjector` solo escribe para `order.confirmed.v1`.
- `OrderDetailResponse` y `OrderResponse` usan `OrderStatus`: el enum se publica en ambos esquemas HTTP. El listado recibe status como String y lo convierte en `OrderWebMapper`; `OrderSummaryResponse` no necesita un campo nuevo.
- `OrderProjectorSupport.transition` tiene un switch exhaustivo sobre OrderStatus: añadir REJECTED exige actualizar ese fixture sin cambiar sus pruebas anteriores.
- `api/events/` y aceptaciones de oasdiff son zona protegida. Solo PERSONA crea los pares descritos aquí y acepta incompatibilidades.

PERSONA ya ha aportado los once pares en `api/events/`. Su entrega no equivale a verificación: las tareas 1.1/1.2 se marcan únicamente cuando pasen los tests de 1.4/1.5. Si un esquema difiere de las recetas de las secciones 2 o 4, detenerse e informar de archivo y discrepancia; no editarlo.

Las decisiones siguientes fueron confirmadas por Oscar el 2026-12-05; no quedan elecciones materiales pendientes.

## Goals / Non-Goals

**Goals:** contratos completos que PERSONA pueda escribir sin inventar campos; consumidores preparados con el mínimo cambio; separar lo documentado para los siguientes changes de lo ejecutable en esta entrega.

**Non-Goals:** no implementar transporte del checkout ni crear mappers de comandos/respuestas sin consumidores. La traducción RESERVATION_CANCELLED y el límite del importe son obligaciones documentadas de sus fronteras futuras, no adaptadores productivos de este change. No añadir motivo/saga a `OrderProjectionEvent`, documentos de lectura o DTO HTTP.

## Decisions

### 1. Tres topics de checkout, solo documentados

| Topic | Tipos | Productor futuro | Declarante / primer change | Grupo consumidor futuro |
|---|---|---|---|---|
| `inventory.checkout-commands` | ReserveStock, ReleaseStock | ordering-service, orquestador | módulo inventory, cambio de inventario 3b | `inventory-checkout` |
| `payments.checkout-commands` | CapturePayment, RefundPayment | ordering-service, orquestador | payments-service, cambio de pagos 3a | `payments-checkout` |
| `ordering.checkout-replies` | las seis respuestas | inventory y payments-service, desde sus outbox | ordering-service, cambio del orquestador | `checkout-orchestrator` |

En los tres: clave textual del UUID `sagaId`, seis particiones, `cleanup.policy=delete`, `retention.ms=604800000`, `retention.bytes=-1`. Las configuraciones futuras viven en `infrastructure/config` de cada dueño; aquí no se crean beans, propiedades, dependencias ni declaraciones Kafka.

**Por qué siete días:** son canales operativos, no fuentes de reconstrucción. El estado durable estará en `checkout_saga` y los outbox de cada dueño. Desde COMPENSATION_STUCK, el relanzamiento administrativo genera un comando nuevo mediante el outbox; no necesita releer mensajes antiguos. `ordering.order-events`, en cambio, conserva su retención indefinida para reconstruir vistas. No se garantiza que un consumidor parado más de siete días encuentre el mensaje original en Kafka: esa limitación no se oculta ni se sustituye por replay indefinido.

**Alternativas:** un único topic de comandos obliga a filtrar órdenes ajenas; uno por tipo multiplica configuración sin necesidad. Retención indefinida confunde canales de ejecución con historial; se descarta por decisión humana.

Cada consumidor futuro declara y usa su DLT:

| Topic origen | DLT | Responsable |
|---|---|---|
| `inventory.checkout-commands` | `inventory.checkout-commands-dlt` | consumidor inventory, 3b |
| `payments.checkout-commands` | `payments.checkout-commands-dlt` | consumidor payments-service, 3a |
| `ordering.checkout-replies` | `ordering.checkout-replies-dlt` | consumidor orquestador |

Los DLT conservan clave, contenido recuperable, cabeceras de origen y partición; seis particiones y sin compactar, como la política común. No se introduce aquí una política numérica de retención distinta para DLT.

La futura configuración aplica **toda** la política común de `docs/events.md`, no solo «tres reintentos»: fatal/veneno sin reintento; infraestructura con 500 ms, ×2 y tope 30 s sin agotarse; inesperadas con 100/200/400 ms adicionales al intento inicial y presupuesto por consumidor/topic/partición/offset; DLT confirmado antes de avanzar; fallo del DLT conserva pendiente y presupuesto, con reintento sin límite. No se modifica ningún manejador protegido actual.

### 2. Receta exacta de los diez esquemas de checkout (PERSONA)

Cada fila del inventario de abajo crea **dos archivos**: `api/events/<base>.schema.json` y `api/events/<base>.example.json`. Los diez schemas son independientes: no extraer archivos comunes ni usar referencias externas; si se usan `$defs`, se repiten localmente.

Metadatos y reglas comunes de **cada** schema:

- `$schema`: `https://json-schema.org/draft/2020-12/schema`.
- `$id`: `https://shop.example/events/<base>.schema.json`; `title`: `<Tipo> v1`; descripción en español.
- Raíz `type: "object"` con `required: ["eventId","type","version","occurredAt","sagaId","payload"]`. Solo en comandos se añade `"orderId"` a required y properties.
- `eventId`, `sagaId` y, en comandos, `orderId`: `{"type":"string","format":"uuid"}`.
- `type`: `{"const":"<Tipo>"}`; `version`: `{"const":1}`; `occurredAt`: `{"type":"string","format":"date-time"}`.
- `payload`: objeto con los required/properties de su fila. En cuerpos vacíos basta `{"type":"object"}`; el ejemplo usa `{}`.
- Raíz, payload y objetos de línea admiten propiedades adicionales: omitir `additionalProperties` o ponerlo a true. Nunca `additionalProperties:false`, `maxProperties:0` ni `unevaluatedProperties:false`.
- Todos los campos definidos son no nulos. No declarar aggregateVersion, messageId, causationId, paymentId o reservationId; tampoco orderId en respuestas. La apertura aditiva no significa prohibir un campo desconocido: son los ejemplos canónicos los que no los contienen.

Definiciones exactas de campos:

| Nombre | Forma |
|---|---|
| `lines` | array, `minItems:1`; cada item objeto con required `productId`, `quantity`; propiedades adicionales admitidas |
| `productId` | string, format uuid |
| `quantity` | integer, minimum 1, maximum 2147483647 |
| `total` | number, minimum 0, maximum **99999999999999999.99**, multipleOf **0.01**, igual que fixedAmount de OrderConfirmed |
| `currency` | string, patrón `^[A-Z]{3}$`; la frontera de negocio usa una moneda reconocida, sin añadir aquí una lista mantenida de monedas |
| `reason` de StockRejected | string, enum exacto `INSUFFICIENT_STOCK`, `UNKNOWN_PRODUCT`, `RESERVATION_CANCELLED` |

La unicidad por productId no la expresa `uniqueItems:true` (no detecta el mismo producto con distinta cantidad): se comprueba adicionalmente en los tests de contrato y se exige a la futura frontera productora.

Inventario completo:

| Tipo | Base de archivo | Dirección | Required del payload | Ejemplo de payload |
|---|---|---|---|---|
| ReserveStock | `reserve-stock.v1` | comando a inventario | `lines` | `{"lines":[{"productId":"a1b2c3d4-e5f6-4a7b-8c9d-0e1f2a3b4c5d","quantity":2}]}` |
| ReleaseStock | `release-stock.v1` | comando a inventario | ninguno | `{}` |
| CapturePayment | `capture-payment.v1` | comando a pagos | `total`, `currency` | `{"total":25.30,"currency":"EUR"}` |
| RefundPayment | `refund-payment.v1` | comando a pagos | ninguno | `{}` |
| StockReserved | `stock-reserved.v1` | respuesta de inventario | ninguno | `{}` |
| StockRejected | `stock-rejected.v1` | respuesta de inventario | `reason` | `{"reason":"INSUFFICIENT_STOCK"}` |
| StockReleased | `stock-released.v1` | respuesta de inventario | ninguno | `{}` |
| PaymentCaptured | `payment-captured.v1` | respuesta de pagos | ninguno | `{}` |
| PaymentDeclined | `payment-declined.v1` | respuesta de pagos | ninguno | `{}` |
| PaymentRefunded | `payment-refunded.v1` | respuesta de pagos | ninguno | `{}` |

Para escribir cada ejemplo: sobre común con UUID válido y **eventId distinto por mensaje**, el tipo de su fila, version 1 y occurredAt `2026-12-05T10:15:30Z`. Usar sagaId `713be12a-bf25-40d8-9297-309c3f670932`; los cuatro comandos añaden orderId `1f0a0fbb-2f6a-4b6e-9b42-6f6c2b8f5c11`. Pegar el payload de la fila; no añadir ningún otro campo. Los UUID son identificadores sintéticos, no secretos.

`eventId` se mantiene por coherencia con `docs/events.md`: identifica también un comando y sirve para deduplicar entregas. Un reenvío de una misma fila outbox conserva eventId; un comando nuevo de relanzamiento tiene otra identidad de mensaje y la misma saga. La idempotencia económica por saga/acción sigue siendo obligación del participante, no del schema.

**Alternativas:** messageId rompería la uniformidad; aggregateVersion aparentaría una transición del pedido que estos mensajes no son. No añadir identificadores técnicos sin usuario.

### 3. Traducción del motivo e importe: contrato ahora, fronteras después

| Respuesta externa | Entrada futura al dominio de ordering |
|---|---|
| StockRejected / INSUFFICIENT_STOCK | `CheckoutReply.StockRejected(sagaId, INSUFFICIENT_STOCK)` |
| StockRejected / UNKNOWN_PRODUCT | `CheckoutReply.StockRejected(sagaId, UNKNOWN_PRODUCT)` |
| StockRejected / RESERVATION_CANCELLED | `CheckoutReply.StockRejected(sagaId, INVENTORY_TIMEOUT)` |
| StockReserved, StockReleased, PaymentCaptured, PaymentDeclined, PaymentRefunded | record homónimo de `CheckoutReply` con sagaId |

Inventario emitirá RESERVATION_CANCELLED si ReserveStock encuentra la reserva marcada RELEASED antes de su creación (`cancelledBeforeCreation`). No deduce ni publica un timeout: describe un hecho local. En ordering el único camino que solicita ReleaseStock antes de StockReserved es el timeout de inventario. Por eso su adaptador futuro traduce ese hecho a INVENTORY_TIMEOUT; la SAGA ya no está en RESERVING_STOCK e ignora la respuesta StockRejected tardía. No se añade RESERVATION_CANCELLED a `CheckoutFailureReason`, ni se modifica `CheckoutSaga`.

El escenario «Reserva cancelada tiene traducción contractual explícita» verifica aquí **documentación y forma contractual**, no un mapper productivo inexistente. El change del orquestador implementará y probará esa traducción al introducir su adaptador de respuestas. No escribir una traducción solo dentro del test para fingir cobertura productiva.

CapturePayment impone el mismo rango decimal que OrderConfirmed para que un importe válido de captura sea representable al confirmar. El adaptador futuro que construya el comando validará **antes** de encolarlo, sin redondear ni recalcular. Los tests actuales ejercitan el schema con precisión decimal exacta; no se atribuye a `CheckoutData` una validación que no tiene. Tampoco se aprovecha este change para limitar monedas ni resolver H8 sobre precios y cupones.

**Alternativas:** traducir en Inventario a INVENTORY_TIMEOUT atribuye una causa que no conoce; ampliar ahora el enum del dominio cambia la entrega anterior. Redondear importes alteraría dinero: descartado.

### 4. Receta exacta de OrderRejected v1 (PERSONA)

Crear solo `api/events/order-rejected.v1.schema.json` y `api/events/order-rejected.v1.example.json`.

- Mismos `$schema`, patrón de `$id` y apertura aditiva de la sección 2; `title: "OrderRejected v1"`.
- Raíz objeto, required **exactos**: `eventId`, `type`, `version`, `occurredAt`, `orderId`, `aggregateVersion`, `payload`.
- eventId/orderId string UUID; type const OrderRejected; version const 1; occurredAt string date-time.
- aggregateVersion integer, minimum 2, maximum 2147483647.
- Payload objeto, required **exactos**: `fromStatus`, `toStatus`, `sagaId`, `reason`, `lines`.
- fromStatus string, enum **exacto**: PENDING, PAYING, PAID, SHIPPED, CANCELLED, REFUNDED. No restringir a PENDING ni incorporar REJECTED como origen.
- toStatus const REJECTED. sagaId string UUID, **dentro de payload**, no en la raíz.
- reason string, enum **exacto** de `CheckoutFailureReason`: INSUFFICIENT_STOCK, UNKNOWN_PRODUCT, PAYMENT_DECLINED, INVENTORY_TIMEOUT, PAYMENT_TIMEOUT. No RESERVATION_CANCELLED.
- lines usa la misma forma de la sección 2. Prueba complementaria de productId no repetido.
- No declarar fixedAmount, total, currency, customerId, customerName ni productName; el ejemplo no los incluye. Como en contratos publicados, la evolución aditiva permite propiedades desconocidas.

Ejemplo completo acordado:

```json
{
  "eventId": "3bbf34f2-a3b8-48e3-9a48-447c406e78b2",
  "type": "OrderRejected",
  "version": 1,
  "occurredAt": "2026-12-05T10:15:30Z",
  "orderId": "1f0a0fbb-2f6a-4b6e-9b42-6f6c2b8f5c11",
  "aggregateVersion": 2,
  "payload": {
    "fromStatus": "PENDING",
    "toStatus": "REJECTED",
    "sagaId": "713be12a-bf25-40d8-9297-309c3f670932",
    "reason": "INSUFFICIENT_STOCK",
    "lines": [
      {
        "productId": "a1b2c3d4-e5f6-4a7b-8c9d-0e1f2a3b4c5d",
        "quantity": 2
      }
    ]
  }
}
```

Topic `ordering.order-events`, clave **orderId**, no sagaId. Es un evento del pedido, no una respuesta del checkout. Se conserva el motivo original cuando hayan acabado las compensaciones; aquí solo se define y consume el contrato, no se realiza la transición.

REJECTED es terminal. Los seis schemas v1 publicados quedan byte a byte intactos: no ampliar su enum de origen. El nuevo schema acepta los seis orígenes previos porque valida forma, no la máquina de estados. Documentar en «Evolución» la excepción explícita de destino terminal; no hacer depender su vocabulario de `OrderStatus.values()`.

**Alternativa:** ampliar todos los enums publicados obliga a editar contratos protegidos sin existir una transición saliente de REJECTED; innecesario y descartado. La ampliación HTTP es independiente y se revisa con oasdiff.

### 5. Consumidores antes que productor, con cambios mínimos

| Consumidor / punto actual | Cambio | Invariantes |
|---|---|---|
| Catálogo, `OrderEventMessageMapper.toCommand` | caso explícito OrderRejected → `SalesAction.RELEASE` | líneas originales, deduplicación atómica `(productId,eventId)`, no SELL ni REVERT |
| Ordering, `OrderProjectionEventMapper.toEvent` | caso OrderRejected → tipo interno `order.rejected.v1`, estado `OrderStatus.REJECTED`, transición sin snapshot ni importe | mismo orderId, aggregateVersion y occurredAt |
| Resumen, `OrderSummaryProjector` | reutilizar proyección existente | estado/version juntos con filtro menor; snapshot independiente |
| Detalle, `OrderDetailProjector` | reutilizar proyección existente | historial REJECTED con fecha del evento, sin motivo ni saga |
| Ventas, `DailySalesProjector` | recibe el tipo conocido a través del mapper; su guard actual no escribe | cero contribuciones/totales nuevos; no exige importe ni resta ventas brutas |

Añadir REJECTED a `ordering.domain.model.OrderStatus`, **no** a estados o motivos del coordinador. Los DTO de transporte actuales ya ignoran propiedades adicionales: no necesitan guardar reason ni sagaId para estos efectos. No modificar `OrderProjectionEvent`, `OrderDetailDocument.History`, sus firmas ni el almacenamiento para anticipar el paso 8.

Catálogo libera su reserva proyectada incluso para INSUFFICIENT_STOCK: OrderPlaced la incrementó aunque la reserva real haya fallado. No se trata de llamar InventoryFacade.release ni de alterar availableStock. RELEASE ya admite suma conmutativa; rechazo antes de creación puede dejar saldo intermedio negativo, luego converge a cero. No aplicar un suelo ni reordenar artificialmente eventos.

Reusar la protección existente de los proyectores: rechazo v2 seguido de creación v1 completa snapshots y mantiene REJECTED/v2; duplicados no repiten historia; un rechazo antiguo solo añade historia y no sobrescribe estado superior. Esto no autoriza transiciones imposibles del agregado: prueba la tolerancia del transporte.

Tests usan el ejemplo canónico o publicaciones sintéticas **desde tests**, nunca un productor productivo nuevo ni llamadas a un inexistente Order.reject(). Para GET, preparar vistas Mongo desde eventos: no insertar un pedido SQL REJECTED ni modificar restricciones de BD. Las filas de comandos que necesite el fixture pueden seguir PENDING y deben quedar intactas.

Actualizar solo el switch exhaustivo de `OrderProjectorSupport` para REJECTED y sus tests afectados; `OrderReadModelFixtures` no necesita inventar rechazos legados. No modificar fixtures globales ni guardianes para hacer pasar el cambio.

### 6. API, oasdiff y ninguna migración

`OrderWebMapper.listingCriteria` reconocerá REJECTED por el enum. `OrderQueryController` y sus rutas/autorizaciones no cambian. Una vista completa REJECTED devuelve HTTP 200 en detalle; el filtro de listado devuelve los resúmenes visibles con el formato previo. No se añaden motivo ni sagaId, versiones, historial, endpoints o permisos.

Efecto lateral deliberado: regenerar OpenAPI amplía los enums de **OrderDetailResponse.status y OrderResponse.status**, incluso aunque ningún comando nuevo produzca ese estado. El parámetro status sigue siendo String en el contrato actual y los resúmenes no adquieren un campo nuevo.

Ejecutar `OpenApiExportIT` para generar `target/openapi.yaml` y copiarlo a `api/openapi.yaml`, sin edición manual. Para el primer pase de generación se puede seleccionar solo `should_export_contract_when_documentation_is_enabled`; después de copiar se ejecuta el IT completo, incluida su comparación exacta.

Comparar con la misma base que el gate: origin/main si contiene el contrato, HEAD en otro caso; `tufin/oasdiff:v1.12.2 breaking ... --fail-on ERR`, además de diff y Spectral. No se afirma que esté aceptado antes de ejecutarlo. Si pide aceptación por ampliación de enum, detenerse y entregar la salida exacta a PERSONA para `api/oasdiff-accepted.txt` antes de repetir el gate; no redactar silenciamientos ni tocar reglas.

No hay escrituras productivas REJECTED ni nuevos datos persistidos en PostgreSQL. No se necesita migración, y V18 permanece reservada para checkout_saga (ADR 0021). Si la implementación descubre que requiere una migración o cambiar un guardián, detenerse y preguntar; no ocupar V18 ni inventar un mecanismo de compatibilidad.

### 7. Documentación y verificación contractual

En `docs/events.md` añadir «Comandos y respuestas del checkout» con inventario de diez tipos, sobre, payloads, límites, rutas, topics y DLT, productores/declarantes/grupos, retención justificada, deduplicación y tabla de traducción de la sección 3. Distinguir siempre contrato futuro de infraestructura aún no implementada.

En la parte de Pedidos: séptima fila OrderRejected; sobre con sagaId en payload solo para este tipo; cinco motivos, líneas, clave orderId y destinos/orígenes; actualizar recuentos y correspondencia de consumidores en las secciones afectadas. Mantener decisiones de privacidad, separación de historia legada, retención indefinida y política común completas. La documentación describe recepción del tipo nuevo, no publicación actual.

Reutilizar la dependencia de validación JSON Schema ya presente en la raíz:

- `CheckoutMessagingContractTest` nuevo, junto a los tests contractuales de ordering: inventario de diez pares, metaschema 2020-12, formats activados, ejemplos válidos, required, UUID, fechas, enums, rangos y decimal exacto; duplicados por productId como comprobación adicional. Mutaciones de ejemplos solo en memoria o directorios temporales.
- `CheckoutMessagingContractDocumentationTest` nuevo: tablas/documentación concordantes con schemas, sobre, límites, traducción y topología. No limitarlo a comprobar que existe el archivo: cotejar valores y required reales.
- Extender `OrderEventsContractTest`: inventario de siete, validación de OrderRejected y cinco motivos, campos adicionales y origen terminal excluido; conservar lista explícita de seis orígenes. El escenario heredado «Los seis tipos tienen contrato y ejemplo» conserva su nombre (OpenSpec no admite renombrar escenarios heredados en MODIFIED) y cubre solo los seis pares anteriores; la existencia del par OrderRejected la cubre «Rechazo conserva saga motivo y líneas». La prueba de **serialización de eventos reales** sigue comprobando solo los seis eventos productivos: no fabricar un séptimo productor para satisfacer el inventario.
- Extender `OrderEventsContractDocumentationTest` y los `OrderEventMessageContractTest` de raíz y Catálogo. Copiar exactamente `api/events/order-rejected.v1.example.json` a `catalog-service/src/test/resources/events/`; no crear ejemplos de checkout allí, pues Catálogo no consume esos topics.
- Extender los tests de mapper y los IT existentes de consumo/proyección para recorrer la cadena real, duplicados, concurrencia y desorden. No basta un mapper aislado para demostrar escrituras Mongo.
- Añadir pruebas HTTP sobre vistas REJECTED sin motivo, conservando la caracterización de respuestas anteriores y las reglas de seguridad.

Las pruebas documentales de RESERVATION_CANCELLED y límite de frontera no dan por implementado el adaptador futuro. Los tests de contrato deben seguir pasando sin Spring, Kafka ni bases de datos. No añadir una dependencia compartida entre servicios ni tocar pom.xml.

Los escenarios que solo verifican esquemas o documentación no demuestran invariantes de pedido/stock: no atribuirles comprobaciones de efectos de negocio. Las aserciones de estado pertenecen a las pruebas de consumo, proyección o API que sí ejercitan esos efectos.

Para este change, ejecutar en serie los unitarios de raíz, `verify` de catalog-service y en raíz únicamente los IT nuevos/modificados más `OrderApiCharacterizationIT`, `OrderApiBaselineIT` y `OpenApiExportIT`, con selección explícita por nombre. No lanzar todas las suites de ordering e identity. Verify corresponde al loop, no a una ejecución manual de la tarea 5.3; esa tarea solo revisa que no haya productores, declaraciones de topics, migraciones ni dependencias nuevas.

### Reglas de arquitectura

- ADR 0013 mantiene los contextos y el shared kernel cerrados; ADR 0014 prohíbe acceder a persistencia ajena. Catálogo no importa ordering ni inventory: mensajes propios y mapper de entrada. Lo comprueban `ContextMapTest`, `ModuleBoundariesTest` y `TableOwnershipTest`.
- ADR 0021 añade el contrato asíncrono del checkout; no se crea aquí un puerto Java entre contextos ni se cambia la reserva síncrona actual. Las declaraciones y relaciones de ejecución nuevas esperan a sus respectivos changes.
- `ordering.domain.checkout` sigue sin Spring, Kafka ni clientes HTTP; aplicación solo depende hacia dominio. Guardianes existentes: `ArchitectureTest` y `OrderingKafkaArchitectureTest`; no se editan.
- Los listeners existentes permanecen en `infrastructure/adapters/in/messaging`, solo traducen y llaman al puerto; no se introduce lógica de negocio, transacciones ni llamadas a adaptadores de salida en ellos.
- `readmodel` conserva exclusivamente los tipos de dominio permitidos por ADR 0018; no importa CheckoutFailureReason, CheckoutSaga ni eventos de dominio. Se reutiliza OrderStatus.REJECTED.
- Catálogo mantiene `CatalogKafkaArchitectureTest`, sus puertos de aplicación y proyección atómica existente. No hay DTO ni librería compartida entre servicios.
- No se añaden contenedores/componentes/relaciones ejecutables: `docs/architecture/workspace.dsl` no cambia en esta mitad. Los changes que habiliten mensajes actualizarán sus relaciones con evidencia de ficheros, sin anticiparlas aquí.

## Risks / Trade-offs

- [Consumidor antiguo ignora OrderRejected] → desplegar y comprobar los cuatro consumidores antes de habilitar cualquier productor; no basta publicar el schema.
- [Retención de siete días caduca mensajes no consumidos] → canal operativo, no historial; conservar estado/outbox y relanzamiento nuevo. No prometer replay de checkout tras siete días.
- [Schema válido no demuestra idempotencia económica] → aquí verificar forma y efectos de lectura; los participantes futuros probarán acción/compensación e identidad por saga.
- [Importe admitido en dominio pero no en transporte] → validación futura de salida antes de encolar, sin redondeo; no atribuirla al dominio actual.
- [Confundir reserva de ventas con stock] → probar RELEASE sin variar vendidos, availableStock ni datos de comandos.
- [Enum HTTP ampliado rompe clientes exhaustivos] → contrato regenerado, diagnóstico real de oasdiff y aceptación humana cuando la exija.
- [Docker no responde en esta sesión] → no se pueden declarar verdes IT ni oasdiff; arrancar Docker para la implementación, sin mocks de persistencia ni tests desactivados.

## Migration Plan

No hay migración de BD. Orden:

1. Verificar con los tests de 1.4/1.5 los once pares protegidos ya aportados por PERSONA según las secciones 2 y 4, sin editar contratos; marcar 1.1/1.2 solo tras esa comprobación y detenerse ante discrepancias.
2. Actualizar documentación y pruebas de contratos; preparar los consumidores y REJECTED en las lecturas.
3. Regenerar OpenAPI, resolver con PERSONA cualquier aceptación y ejecutar tests/gates.
4. Desplegar primero Catálogo y ordering con los cuatro consumidores compatibles; comprobar los contratos y pruebas sintéticas sin habilitar productores de negocio.
5. En changes posteriores, declarar topics/DLT al primer uso, añadir participantes y orquestador. El productor de OrderRejected solo se habilita cuando todos los consumidores desplegados lo interpreten.

Rollback de esta entrega: al no emitir OrderRejected todavía, se puede volver al binario anterior sin perder eventos nuevos de ese tipo ni revertir datos. Una vez exista el productor, no volver a consumidores antiguos mientras siga publicando; detenerlo y evaluar offsets/historia antes de cualquier rollback. No borrar contratos, topics históricos ni datos como mecanismo de vuelta atrás.

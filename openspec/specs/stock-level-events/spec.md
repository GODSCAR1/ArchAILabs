# stock-level-events Specification

## Purpose
Distribuir el saldo absoluto de Inventario con identidad y versión persistentes, permitiendo a Catálogo recuperar y reconstruir su disponibilidad sin consultas al productor.

## Requirements

### Requirement: Contrato de saldo absoluto
Inventario SHALL publicar `StockLevelChanged` v1 con `eventId` UUID, `type`, `version` igual a 1, `occurredAt`, `productId` UUID, `stockVersion` entero positivo de 64 bits y `payload.available` entero entre 0 y 2147483647. La clave SHALL ser la representación canónica de `productId`.

#### Scenario: Saldo publicado cumple el contrato
- **WHEN** se publica una disponibilidad de cero o positiva
- **THEN** el mensaje contiene todos los campos requeridos, `type` es `StockLevelChanged`, clave y producto coinciden y `available` es el saldo absoluto, no un incremento

### Requirement: Topic compactado de disponibilidad
`inventory.stock-levels` SHALL tener seis particiones, clave `productId` y política de compactación sin borrado temporal del último valor por producto. El productor SHALL publicar cero explícito para disponibilidad cero, nunca un valor nulo que elimine la clave. El grupo de proyección SHALL ser `catalog-service-stock`.

#### Scenario: Último saldo conservado por producto
- **WHEN** el topic compacta un historial con saldos positivos y cero
- **THEN** conserva el último saldo de cada producto, incluidos los agotados, disponible para consumidores nuevos

### Requirement: Entrega durable ordenada por producto
Cada evento registrado SHALL publicarse al menos una vez. El productor SHALL esperar confirmación del broker antes de darlo por entregado y SHALL publicar versiones no decrecientes por producto, incluso con publicadores y reconciliaciones concurrentes.

#### Scenario: Broker caído conserva publicaciones pendientes
- **WHEN** el broker falla antes de confirmar un envío
- **THEN** el evento sigue pendiente y se publica al recuperarse el broker, sin modificar pedido ni stock

#### Scenario: Publicadores concurrentes conservan el orden por producto
- **WHEN** dos publicadores compiten por versiones consecutivas del mismo producto y la primera sigue pendiente o en vuelo
- **THEN** la segunda no se publica antes de la primera; todos los registros del producto usan la misma partición y versiones no decrecientes

### Requirement: Carga inicial completa
La activación SHALL registrar de forma durable un primer evento para cada saldo existente, incluido cero, con versión inicial 1. Un producto nuevo con saldo SHALL tener también un primer evento.

#### Scenario: Carga inicial incluye todos los saldos existentes
- **WHEN** se activa la publicación sobre productos con stock cero y positivo
- **THEN** todos tienen un evento inicial pendiente con su saldo y versión 1, sin cambiar el saldo ni los pedidos y aunque el broker esté caído

#### Scenario: Primer saldo de un producto nuevo
- **WHEN** se registra por primera vez un saldo autorizado para un producto
- **THEN** se registra conjuntamente su primer evento con versión 1 y el valor absoluto, incluso si es cero

### Requirement: Replay y reconstrucción desde el topic compactado
Catálogo SHALL poder reprocesar el topic sin alterar una proyección actualizada y reconstruir disponibilidad y versión sobre productos existentes usando solo el último evento retenido de cada producto. La reconstrucción SHALL no consultar Inventario ni alterar productos, precios, reseñas o ventas.

#### Scenario: Reprocesar el topic no cambia la proyección
- **WHEN** se reinicia el grupo desde el principio sin borrar disponibilidad ni versión
- **THEN** tras consumir hasta los offsets finales, disponibilidad, versión, resto del producto y fichas cacheadas permanecen iguales

#### Scenario: Reconstrucción desde registros compactados
- **GIVEN** productos existentes y únicamente el último registro de cada producto, con algún producto agotado
- **WHEN** se reinicializan disponibilidad y versión y se reproducen esos registros
- **THEN** se obtiene exactamente la disponibilidad y versión exportadas, incluido el cero, sin necesitar versiones intermedias ni modificar pedido o stock

### Requirement: Errores de stock aislados por topic
Los mensajes de stock ilegibles, con contrato no soportado o campos inválidos, y los no reintentables de la tabla común de `docs/events.md` (Clasificación), SHALL ir sin reintentos a `inventory.stock-levels-dlt`, con seis particiones, origen, clave y contenido. Los fallos de infraestructura SHALL reintentarse sin límite (500 ms, ×2, máx. 30 s), nunca al DLT. El resto SHALL ser inesperado. Los errores de Pedidos SHALL seguir en `ordering.order-events-dlt`.

#### Scenario: JSON inválido de stock no bloquea el siguiente mensaje
- **WHEN** un mensaje ilegible precede a uno válido en la misma partición
- **THEN** el ilegible llega al DLT de stock conservando sus bytes y el válido se proyecta; el rechazo no cambia pedido, stock ni disponibilidad

#### Scenario: Mongo caído no manda eventos de stock al topic de fallos y al volver se proyectan
- **GIVEN** un producto existente y un evento válido de disponibilidad con versión más reciente
- **WHEN** el almacenamiento permanece indisponible durante más de tres intentos de procesamiento
- **THEN** el evento sigue pendiente y se reintenta sin enviarlo al topic de fallos
- **AND** no se avanza a los mensajes posteriores de su partición
- **AND** disponibilidad y versión proyectadas quedan sin cambios, sin modificar pedido ni stock de Inventario
- **WHEN** el almacenamiento vuelve a estar disponible
- **THEN** se proyectan conjuntamente el saldo y la versión del evento y se reanuda el consumo de su partición
- **AND** un duplicado no vuelve a aplicar el cambio
- **AND** el evento tampoco aparece en el topic de fallos tras la recuperación

### Requirement: Fallos inesperados de disponibilidad con presupuesto acotado

El consumidor SHALL permitir tres reintentos de fallos inesperados por registro, adicionales al intento inicial, con esperas de 100, 200 y 400 ms; al agotarlos SHALL enviar el evento al DLT de stock y continuar su partición. El presupuesto SHALL ser independiente del consumidor de ventas, SHALL acumularse aunque cambie el tipo de fallo y SHALL no consumirse ni reiniciarse durante fallos de infraestructura.

#### Scenario: Fallo inesperado de stock va al DLT tras tres reintentos y continúa la partición
- **GIVEN** un evento válido de disponibilidad que falla inesperadamente antes de escribir, seguido de otro válido en la misma partición
- **WHEN** el primero falla en el intento inicial y en sus tres reintentos
- **THEN** llega a `inventory.stock-levels-dlt` tras las esperas de 100, 200 y 400 ms, conservando origen, clave y contenido recuperable
- **AND** el siguiente evento se proyecta después de confirmar esa entrega
- **AND** el evento fallido no cambia disponibilidad, versión proyectada, pedido ni stock de Inventario

### Requirement: Entrega confirmada al DLT de stock

El consumidor SHALL conservar pendiente cualquier veneno o inesperada agotada mientras el DLT de stock no confirme su recepción. SHALL reintentar la entrega sin límite, sin confirmar el offset ni avanzar a mensajes posteriores de su partición y sin reiniciar el presupuesto agotado de inesperadas.

#### Scenario: DLT de stock indisponible conserva el evento y bloquea el avance
- **GIVEN** un veneno o un evento con reintentos inesperados agotados y otro válido detrás en la misma partición
- **WHEN** el DLT de stock no confirma la entrega
- **THEN** el offset no avanza y el evento posterior no se proyecta
- **AND** se sigue intentando conservar el evento en el DLT sin modificar pedido ni stock de Inventario
- **WHEN** el DLT vuelve a confirmar
- **THEN** conserva el evento con su origen, clave y contenido recuperable y el consumidor procesa el siguiente

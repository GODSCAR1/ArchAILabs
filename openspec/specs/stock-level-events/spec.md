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

Los mensajes de stock ilegibles, con contrato no soportado o campos inválidos SHALL ir sin reintentos a `inventory.stock-levels-dlt`. Los fallos transitorios SHALL reintentarse sin límite, con espera exponencial de hasta 30 segundos, nunca ir al DLT y conservar pendiente el evento en su partición. Catálogo SHALL declarar este DLT con seis particiones y conservar origen, clave y contenido recuperable. Los errores de Pedidos SHALL seguir en `ordering.order-events-dlt`.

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

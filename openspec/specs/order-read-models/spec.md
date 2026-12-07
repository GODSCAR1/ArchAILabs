# order-read-models Specification

## Purpose
Mantener vistas de pedidos reproducibles desde su historial durable, independientes de las escrituras y recuperables tras duplicados, desorden, fallos o paradas.

## Requirements

### Requirement: Vistas derivadas independientes

El sistema SHALL mantener vistas independientes de resumen y detalle a partir de eventos durables. El resumen SHALL conservar cliente, nombre capturado y métricas de líneas y unidades. El detalle SHALL conservar cliente, líneas con nombres capturados, fecha disponible del snapshot, estado, versión e historial de estados con la fecha del evento. La proyección SHALL no modificar pedidos ni stock.

#### Scenario: Secuencia normal completa ambas vistas
- **WHEN** se consumen creación v1, inicio de pago v2 y confirmación v3 del mismo pedido
- **THEN** ambas vistas quedan en PAID con versión 3, cliente y datos capturados correctos
- **AND** el detalle conserva las líneas y las entradas PENDING, PAYING y PAID con sus fechas originales
- **AND** pedido y stock no cambian por la proyección

### Requirement: Repetición y desorden sin regresión

El estado y la versión de una vista SHALL avanzar solo ante versiones superiores. Los datos inmutables del snapshot SHALL completarse idempotentemente aunque llegue una versión antigua. El historial SHALL añadir cada pareja de estado y fecha una sola vez, también para eventos retrasados. Repetir eventos SHALL no duplicar líneas ni métricas.

#### Scenario: Evento duplicado no altera la vista
- **WHEN** se procesa dos veces el mismo evento de confirmación ya aplicado
- **THEN** ambas vistas permanecen idénticas y el historial no contiene una entrada repetida

#### Scenario: Confirmación anterior al inicio de pago no retrocede
- **WHEN** se consume confirmación v3 antes de inicio de pago v2 de un pedido con snapshot
- **THEN** las vistas permanecen en PAID con versión 3 y el detalle conserva ambas entradas históricas

#### Scenario: Confirmación anterior a creación completa el pedido
- **WHEN** se consume confirmación v3 para un pedido desconocido y después su creación v1
- **THEN** ambas vistas quedan completas con el cliente, nombres, fecha y métricas de la creación
- **AND** el detalle contiene todas sus líneas, permanece en PAID con versión 3 y conserva las dos entradas históricas sin duplicados

#### Scenario: Pago abandonado conserva ambas transiciones
- **WHEN** tras la creación se consumen inicio de pago y abandono del intento
- **THEN** las vistas quedan PENDING con la versión del abandono y el historial conserva PAYING y PENDING con sus respectivas fechas

### Requirement: Consumo recuperable por vista
Cada vista SHALL consumir su grupo desde el principio del topic; el offset confirmado es su único progreso. Los fallos SHALL clasificarse con la tabla común de `docs/events.md` (Clasificación): lo no reintentable va al topic de fallos sin reintentos ni bloquear la partición; la infraestructura se reintenta sin límite (500 ms, ×2, máx. 30 s), nunca al DLT; el resto es inesperado. La idempotencia SHALL absorber la entrega al menos una vez, sin borrar el historial de origen.

#### Scenario: Payload corrupto no bloquea el siguiente evento
- **WHEN** el grupo encuentra un evento ilegible seguido de otro válido
- **THEN** el evento ilegible va al topic de fallos sin reintentos
- **AND** el siguiente evento se proyecta y pedido y stock no cambian

#### Scenario: Fallo después de escribir permite reintento
- **WHEN** una vista se escribe correctamente pero no se confirma el offset de su grupo
- **THEN** el siguiente intento repite el evento sin duplicar historial y confirma el offset solo tras completar su aplicación

#### Scenario: Consumidores concurrentes no comparten un progreso
- **WHEN** dos grupos de proyección distintos consumen a la vez el mismo topic
- **THEN** cada grupo confirma sus propios offsets y avanza independientemente, sin compartir progreso con el otro

#### Scenario: Mongo caído no manda eventos al topic de fallos y al volver se proyectan
- **GIVEN** un evento válido para la vista de resumen o de detalle y otro posterior en su misma partición
- **WHEN** el almacenamiento permanece indisponible durante más de cuatro intentos de procesamiento de esa vista
- **THEN** su grupo conserva pendiente el primer evento, sin enviarlo al DLT ni confirmar su offset ni proyectar el siguiente
- **AND** la indisponibilidad no modifica pedido ni stock
- **WHEN** se recupera el almacenamiento
- **THEN** ambos eventos se proyectan sin duplicar efectos y ninguno aparece en el DLT

#### Scenario: Si el topic de fallos no acepta el mensaje, el offset no avanza y se reprocesa
- **GIVEN** un evento no reintentable o una inesperada agotada seguida de otro evento válido en la misma partición
- **WHEN** el topic de fallos no confirma la publicación
- **THEN** el grupo no confirma el offset ni procesa el siguiente evento y sigue intentando conservar el primero
- **AND** el fallo de entrega no modifica pedido ni stock
- **WHEN** el topic de fallos vuelve a confirmar
- **THEN** conserva origen, clave y contenido recuperable del evento y el grupo continúa con el siguiente

### Requirement: Importación reproducible de pedidos antiguos

El sistema SHALL importar un snapshot de versión 1 por pedido sin evento de creación ni importación. Su estado SHALL ser el estado de origen del evento de versión 2 si existe, o el estado actual si no tiene eventos. SHALL conservar cliente, nombre disponible y líneas, con nombres de producto nulos. Los eventos posteriores SHALL ganar por versión. La importación SHALL no modificar pedido ni stock.

#### Scenario: Importación de pedidos previos en varios estados
- **GIVEN** pedidos anteriores al historial de eventos en PENDING, PAYING, PAID, SHIPPED, CANCELLED y REFUNDED, sin eventos y con líneas diferentes
- **WHEN** se ejecuta la importación
- **THEN** cada uno obtiene exactamente un snapshot durable de versión 1 con su estado y líneas originales, el nombre disponible del cliente y nombres de producto nulos
- **AND** ambas vistas se reconstruyen con esos valores y una entrada histórica de importación; pedido y stock no cambian

#### Scenario: Importación respeta snapshots existentes y nombres ausentes
- **GIVEN** pedidos con evento de creación o importación, y otro sin ninguno de esos eventos cuyo cliente no tiene nombre disponible
- **WHEN** se ejecuta la importación y después se reanuda la actualización
- **THEN** no se importan los pedidos que ya tienen snapshot y el otro conserva nombre nulo y métricas correctas
- **AND** no se duplican snapshots y pedido y stock permanecen intactos

#### Scenario: Pedido antiguo cancelado conserva su transición tras importar
- **GIVEN** un pedido antiguo inicialmente PENDING que fue cancelado después de habilitar el historial, con evento de cancelación versión 2 cuyo estado de origen es PENDING, sin evento de creación ni importación
- **WHEN** se importa y se reproduce la cancelación antes que el snapshot importado
- **THEN** se registra exactamente un snapshot de versión 1 y estado PENDING, y ambas vistas quedan completas en CANCELLED con versión 2
- **AND** se conservan líneas, cliente y las dos entradas históricas, sin modificar pedido ni stock ni repetir la liberación de su reserva

### Requirement: Pausa y reconstrucción independientes

El sistema SHALL poder detener las proyecciones sin detener los comandos y recuperarlas al reanudar el consumo de sus grupos. SHALL permitir reconstruir una vista en un destino nuevo consumiendo el topic desde el principio, y reconstruir un destino vaciado reiniciando su grupo desde el principio, con la pasada legada para los eventos que no están en el topic. Reprocesar el topic sin vaciar el destino SHALL no cambiar su contenido. Las reconstrucciones SHALL producir el mismo contenido lógico.

#### Scenario: Cinco comandos durante una parada se recuperan
- **GIVEN** las proyecciones detenidas
- **WHEN** se completan cinco comandos válidos y se reanuda el consumo de los grupos
- **THEN** las vistas no cambian durante la parada y después reflejan todos los eventos de esos comandos
- **AND** la recuperación no vuelve a ejecutar sus efectos sobre pedidos ni stock

#### Scenario: Reconstrucción de resúmenes en un destino v2
- **WHEN** se inicia una proyección nueva de resúmenes hacia un destino nuevo consumiendo el topic desde el principio
- **THEN** al alcanzar el mismo evento que la original ambas contienen los mismos documentos y valores
- **AND** la original sigue disponible y conserva su progreso independiente

#### Scenario: Reconstrucción del detalle tras vaciado y reinicio
- **WHEN** se detiene la proyección de detalle, se vacía su destino, se reinicia su grupo desde el principio y se reanuda
- **THEN** al consumir el mismo evento anterior a la parada se obtiene el mismo contenido lógico que antes del vaciado, incluidos nombres, versiones e historial

#### Scenario: Reprocesar el topic sin vaciar no cambia la vista
- **WHEN** se reinicia el grupo desde el principio sin vaciar el destino y se reanuda
- **THEN** las vistas quedan idénticas a las de antes del reprocesado
- **AND** pedido y stock no cambian

### Requirement: Consultas sin acceso al almacenamiento de comandos

Las lecturas de pedidos SHALL obtener los datos de las vistas, sin cargar el agregado, consultar los datos de escritura del pedido ni contactar con Catálogo. La resolución de la cuenta del actor SHALL seguir siendo un control de seguridad independiente por petición.

#### Scenario: GET de pedidos sin lecturas de datos de escritura
- **GIVEN** vistas completas y un usuario autorizado
- **WHEN** consulta GET `/api/orders?status=PAID` y GET `/api/orders/{id}` de un pedido visible
- **THEN** ambas respuestas son HTTP 200 y ejecutan cero consultas de datos de escritura del pedido y cero llamadas a Catálogo
- **AND** la consulta de seguridad que resuelve el actor se contabiliza por separado; pedido y stock no cambian

### Requirement: Fuentes disjuntas de proyección

La pasada de reconstrucción legada SHALL procesar únicamente los eventos del historial que no fueron publicados en el topic, y el consumidor SHALL procesar únicamente lo que llega por el topic. Un mismo pedido con eventos en ambas fuentes SHALL converger al mismo resultado que si se hubieran procesado en orden, sin duplicar ni perder eventos.

#### Scenario: Un pedido con eventos en ambas fuentes converge sin duplicar
- **GIVEN** un pedido con un evento anterior a la publicación (fuera del topic) y otro posterior (en el topic)
- **WHEN** se ejecuta la pasada legada y se consume el topic
- **THEN** ambas vistas quedan completas con el estado y la versión correctos
- **AND** no se duplica el historial ni las líneas, y pedido y stock no cambian

### Requirement: Fallos inesperados de vistas con presupuesto independiente

Cada grupo de resumen y detalle SHALL permitir tres reintentos inesperados por registro, adicionales al intento inicial, con esperas de 100, 200 y 400 ms, y después entregar al DLT antes de continuar. El presupuesto SHALL acumularse aunque cambie el tipo de fallo, SHALL no consumirse ni reiniciarse durante fallos de infraestructura y SHALL no compartirse entre grupos ni reiniciarse si falla el DLT.

#### Scenario: Fallo inesperado de resumen va al DLT tras tres reintentos y continúa la partición
- **GIVEN** un evento válido que falla inesperadamente en resumen antes de escribir y otro válido detrás en la misma partición
- **WHEN** resumen falla en el intento inicial y en los tres reintentos
- **THEN** su grupo entrega el primero al DLT tras las esperas de 100, 200 y 400 ms y después proyecta el siguiente
- **AND** el evento fallido no escribe su resumen ni modifica pedido ni stock
- **AND** detalle y ventas diarias conservan sus offsets y su procesamiento independientes

#### Scenario: Fallo inesperado de detalle va al DLT tras tres reintentos y continúa la partición
- **GIVEN** un evento válido que falla inesperadamente en detalle antes de escribir y otro válido detrás en la misma partición
- **WHEN** detalle falla en el intento inicial y en los tres reintentos
- **THEN** su grupo entrega el primero al DLT tras las esperas de 100, 200 y 400 ms y después proyecta el siguiente
- **AND** el evento fallido no escribe su detalle ni modifica pedido ni stock
- **AND** resumen y ventas diarias conservan sus offsets y su procesamiento independientes

#### Scenario: Los grupos no comparten el presupuesto de un mismo registro
- **WHEN** resumen y detalle encuentran fallos inesperados al procesar el mismo registro de origen
- **THEN** cada grupo dispone de sus tres reintentos y agota únicamente su propio presupuesto
- **AND** las entregas al DLT permiten identificar el grupo de origen y no modifican pedido ni stock

### Requirement: Rechazo interpretado por resumen y detalle

Resumen y detalle SHALL aceptar OrderRejected v1 y conservar estado REJECTED, orderId, aggregateVersion y occurredAt. El detalle SHALL conservar también sagaId y motivo del rechazo y añadir historia con fecha del evento. Resumen SHALL no exponer motivo. SHALL no requerir importe ni alterar los datos capturados existentes.

#### Scenario: Rechazo actualiza resumen detalle e historial
- **GIVEN** un pedido con snapshot completo y estado PENDING en ambas vistas
- **WHEN** se consume su ejemplo OrderRejected con versión superior
- **THEN** ambas vistas muestran REJECTED con esa versión y el detalle añade una entrada con occurredAt
- **AND** detalle conserva sagaId y motivo original y se conservan cliente, nombres y métricas o líneas según la vista
- **AND** resumen no añade motivo ni sagaId; pedido y stock quedan sin cambios

### Requirement: Rechazo idempotente y sin regresión de vistas

La recepción duplicada o desordenada de OrderRejected SHALL conservar las reglas existentes de versión, snapshot e historial. Un rechazo anterior a la creación SHALL permitir completar después el snapshot sin retroceder REJECTED ni repetir historia. Un rechazo antiguo SHALL no sobrescribir un estado de versión superior, aunque complete el historial.

#### Scenario: Rechazo duplicado no repite historia ni estado
- **WHEN** se aplica dos veces el mismo rechazo a un pedido con snapshot
- **THEN** resumen y detalle quedan idénticos a la primera aplicación y el historial no duplica la entrada
- **AND** pedido y stock quedan sin cambios

#### Scenario: Creación tardía completa el rechazo sin regresión
- **WHEN** llega OrderRejected con aggregateVersion 2 antes de OrderPlaced con aggregateVersion 1 del mismo pedido, ambos con contrato v1
- **THEN** las vistas permanecen incompletas hasta recibir la creación y después conservan REJECTED con versión de agregado 2 y snapshot completo
- **AND** el detalle contiene ambas entradas con sus fechas originales, sin duplicados
- **AND** pedido y stock quedan sin cambios

#### Scenario: Rechazo antiguo solo completa la historia
- **GIVEN** vistas con una versión superior a la de un rechazo recibido
- **WHEN** se proyecta ese rechazo antiguo
- **THEN** estado y versión actuales no retroceden y el detalle añade la entrada histórica si faltaba
- **AND** pedido y stock quedan sin cambios

### Requirement: Ventas diarias reconoce el rechazo sin efecto

El consumidor de ventas diarias SHALL aceptar OrderRejected v1 como tipo conocido sin exigir importe ni crear o modificar contribuciones o totales. SHALL mantener el cómputo de ventas brutas basado solo en confirmaciones y no enviar un rechazo válido al DLT.

#### Scenario: Rechazo no crea ni resta ventas diarias
- **GIVEN** ventas brutas ya contabilizadas para otros pedidos
- **WHEN** se consume un rechazo válido, incluso duplicado, sin importe
- **THEN** no crea contribución para ese pedido y conserva todos los totales y contribuciones previos
- **AND** no lo envía al DLT y pedido y stock quedan sin cambios

### Requirement: Consulta del estado rechazado con su motivo

La API SHALL seguir reconociendo REJECTED en estados y filtro de listado. El detalle completo rechazado SHALL añadir `rejectionReason` cuando esté registrado, sin exponer sagaId, versión ni historial al cliente. Los otros estados y los listados SHALL conservar su forma previa. SHALL mantener autorización, propiedad y lectura exclusiva de vistas.

#### Scenario: Detalle de un pedido rechazado incluye su motivo
- **GIVEN** una vista completa REJECTED visible para el usuario autenticado y con motivo registrado
- **WHEN** consulta GET `/api/orders/{id}`
- **THEN** responde HTTP 200 con status REJECTED, rejectionReason original y todos los campos previos
- **AND** no contiene sagaId, version ni history, no lee datos de escritura del pedido ni consulta Catálogo
- **AND** CUSTOMER ajeno sin lectura global recibe HTTP 404 con type `https://api.master-acdc.dev/problems/order-not-found`, sin revelar motivo ni progreso
- **AND** pedido y stock quedan sin cambios

#### Scenario: Listado acepta el filtro de rechazados
- **GIVEN** vistas completas REJECTED y PENDING visibles para el usuario autenticado
- **WHEN** consulta GET `/api/orders?status=REJECTED`
- **THEN** responde HTTP 200 con solo los resúmenes REJECTED visibles y la forma de respuesta existente
- **AND** no añade motivo ni sagaId y pedido y stock quedan sin cambios

### Requirement: Progreso y versiones independientes en detalle

El detalle SHALL conservar el historial de integración y el último progreso de compra. Su progreso SHALL avanzar solo por el par sagaVersion y stepIndex, nunca por versión del pedido. Eventos antiguos SHALL completar la historia sin retroceder progreso, estado o versión del pedido; duplicados SHALL no repetir entradas.

#### Scenario: Progreso desordenado completa historia sin retroceder
- **WHEN** se proyectan pasos nuevos, antiguos y duplicados de la misma SAGA, incluso con la misma versión observada del pedido
- **THEN** conserva cada evento una sola vez y el progreso de mayor sagaVersion y stepIndex
- **AND** un paso antiguo puede completar la historia sin cambiar el último progreso ni el estado, versión, líneas o nombres del pedido
- **AND** pedido y stock no cambian

#### Scenario: Progreso anterior al snapshot no entrega esqueletos
- **WHEN** llegan pasos y un rechazo antes de la creación y después llega la creación original
- **THEN** la vista permanece incompleta hasta completar el snapshot y entonces conserva progreso, motivo, historia y estado REJECTED sin duplicarlos
- **AND** la creación antigua no borra motivo ni progreso y pedido y stock no cambian

#### Scenario: Reconstrucción conserva motivo y pasos de recuperación
- **WHEN** se reproduce la historia conservada en un destino vacío y después se repite sin vaciar
- **THEN** el detalle converge a los mismos datos capturados, estado, versión, motivo, progreso e historia lógica
- **AND** pedido, comandos y stock no cambian por la reconstrucción

### Requirement: Cliente conserva estados y privacidad

El detalle público SHALL conservar PENDING durante procesamiento, PAID como confirmado y REJECTED al finalizar el rechazo. SHALL añadir solo el motivo de rechazo disponible, sin datos operativos de SAGA. Un cliente ajeno sin lectura global SHALL seguir recibiendo 404; la lectura global existente SHALL no cambiar.

#### Scenario: Cliente observa procesamiento confirmación y rechazo
- **WHEN** el propietario consulta GET `/api/orders/{id}` tras la aceptación 202 y tras proyectarse un resultado exitoso o fallido
- **THEN** cada lectura disponible responde HTTP 200 con PENDING, PAID o REJECTED según lo proyectado; solo REJECTED con motivo registrado añade rejectionReason
- **AND** las respuestas PENDING y PAID conservan exactamente sus campos previos, sin estados operativos ni historial; pedido y stock no cambian por leer

#### Scenario: Detalle ajeno no expone motivo ni progreso
- **WHEN** CUSTOMER sin lectura global consulta GET `/api/orders/{id}` de otro propietario rechazado
- **THEN** responde HTTP 404 con type `https://api.master-acdc.dev/problems/order-not-found`
- **AND** no revela motivo o SAGA y pedido y stock no cambian

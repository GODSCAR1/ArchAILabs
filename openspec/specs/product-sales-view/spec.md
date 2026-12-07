# product-sales-view Specification

## Purpose
Mantener una vista de ventas y reservas por producto derivada por completo de los eventos de Pedidos, y servir la consulta de más vendidos leyendo únicamente esa vista.

## Requirements

### Requirement: Reserva proyectada al crear un pedido

El sistema SHALL incrementar las unidades reservadas de cada producto cuando consume un evento de creación de pedido, sumando la cantidad de cada línea. SHALL proyectar solo el identificador de producto y la cantidad; SHALL no proyectar datos personales del cliente.

#### Scenario: La creación incrementa las unidades reservadas
- **WHEN** llega un evento de creación con líneas de productos y cantidades
- **THEN** las unidades reservadas de cada producto aumentan en la cantidad de su línea
- **AND** las unidades vendidas no cambian

#### Scenario: La creación no proyecta datos personales
- **WHEN** el evento de creación incluye el identificador y el nombre del cliente
- **THEN** la proyección no los conserva ni los expone en la vista

### Requirement: Venta proyectada al confirmar un pedido

El sistema SHALL, al consumir un evento de confirmación, incrementar las unidades vendidas y decrementar las unidades reservadas de cada producto en la cantidad de su línea.

#### Scenario: La confirmación convierte la reserva en venta
- **WHEN** llega un evento de confirmación con líneas de productos y cantidades
- **THEN** las unidades vendidas de cada producto aumentan en la cantidad de su línea
- **AND** las unidades reservadas de cada producto disminuyen en la misma cantidad

### Requirement: Cancelación proyectada según el estado previo

El sistema SHALL proyectar un evento de cancelación según el estado previo del pedido. Con estado previo de creación o de pago en curso, SHALL liberar la reserva decrementando las unidades reservadas. Con estado previo de pagado, SHALL revertir la venta decrementando las unidades vendidas. Con cualquier otro estado previo, SHALL tratarlo como fallo permanente sin reintentos.

#### Scenario: Cancelación antes de pagar libera la reserva
- **WHEN** llega una cancelación cuyo estado previo es de creación o de pago en curso
- **THEN** las unidades reservadas de cada producto disminuyen en la cantidad de su línea
- **AND** las unidades vendidas no cambian

#### Scenario: Cancelación tras pagar revierte la venta
- **WHEN** llega una cancelación cuyo estado previo es de pagado
- **THEN** las unidades vendidas de cada producto disminuyen en la cantidad de su línea
- **AND** las unidades reservadas no cambian

#### Scenario: Cancelación con estado previo no soportado es un fallo permanente
- **WHEN** llega una cancelación cuyo estado previo no es creación, pago en curso ni pagado
- **THEN** el evento va al topic de fallos sin reintentos
- **AND** la vista de ventas y reservas queda sin cambios

### Requirement: Eventos ajenos ignorados

El sistema SHALL ignorar los eventos cuyo tipo no proyecta, incluidos los de pago, sin alterar la vista ni enviarlos al topic de fallos. OrderRefunded SHALL proyectarse como reversión de la venta y OrderRejected SHALL proyectarse como liberación de la reserva, no como tipos desconocidos.

#### Scenario: Los eventos de pago no cambian la vista
- **WHEN** llega un evento de inicio o de abandono de pago
- **THEN** la vista de ventas y reservas queda sin cambios
- **AND** el evento no va al topic de fallos

#### Scenario: Un tipo desconocido no cambia la vista
- **WHEN** llega un evento con un tipo que el sistema no proyecta
- **THEN** la vista de ventas y reservas queda sin cambios
- **AND** el evento no va al topic de fallos

### Requirement: Proyección idempotente
El sistema SHALL aplicar cada evento una sola vez, incluido el reembolso. La comprobación de que un evento ya fue aplicado y su efecto SHALL resolverse en una única operación atómica por producto, de modo que un evento duplicado o procesado en concurrencia SHALL no duplicar su efecto.

#### Scenario: El mismo evento dos veces aplica una sola vez
- **WHEN** el mismo evento se entrega dos veces
- **THEN** las unidades vendidas y reservadas reflejan un único efecto
- **AND** el identificador del evento queda registrado una sola vez

#### Scenario: El mismo reembolso dos veces aplica una sola vez
- **WHEN** el mismo evento de reembolso se entrega dos veces
- **THEN** las unidades vendidas reflejan un único efecto
- **AND** el identificador del evento queda registrado una sola vez

#### Scenario: El mismo evento desde dos hilos aplica una sola vez
- **WHEN** el mismo evento se procesa de forma concurrente
- **THEN** las unidades vendidas y reservadas reflejan un único efecto

### Requirement: Fallos permanentes y transitorios
El sistema SHALL enviar al topic de fallos, sin reintentos ni bloquear la partición, los mensajes con JSON inválido, versión distinta de 1 o cancelación con estado previo no soportado, y los fallos no reintentables de la tabla común de `docs/events.md` (Clasificación). Los fallos de infraestructura SHALL reintentarse sin límite (500 ms, ×2, máx. 30 s), sin ir al topic de fallos y con el evento pendiente en su partición. El resto SHALL ser inesperado.

#### Scenario: JSON inválido va al topic de fallos sin reintentos
- **WHEN** llega un mensaje con JSON inválido
- **THEN** va al topic de fallos sin reintentos
- **AND** la vista queda sin cambios y los mensajes posteriores se siguen consumiendo
- **AND** el rechazo no modifica pedido ni stock

#### Scenario: Versión de contrato distinta de 1 va al topic de fallos sin reintentos
- **WHEN** llega un evento con versión 99
- **THEN** va al topic de fallos sin reintentos
- **AND** la vista queda sin cambios
- **AND** el rechazo no modifica pedido ni stock

#### Scenario: Fallo transitorio se reintenta y aplica una sola vez
- **WHEN** el almacenamiento falla en el primer intento y se recupera
- **THEN** el evento se aplica una sola vez tras el reintento
- **AND** el evento no va al topic de fallos

#### Scenario: Mongo caído no manda pedidos al topic de fallos y al volver se proyectan
- **GIVEN** un evento válido de pedido pendiente de proyectar
- **WHEN** el almacenamiento permanece indisponible durante más de tres intentos de procesamiento
- **THEN** el evento sigue pendiente y se reintenta sin enviarlo al topic de fallos
- **AND** no se avanza a los mensajes posteriores de su partición
- **AND** mientras falla el almacenamiento la vista queda sin cambios, sin modificar pedido ni stock
- **WHEN** el almacenamiento vuelve a estar disponible
- **THEN** el evento se proyecta una sola vez y se reanuda el consumo de su partición
- **AND** el evento tampoco aparece en el topic de fallos tras la recuperación

### Requirement: Consulta de más vendidos
El sistema SHALL exponer la consulta de más vendidos leyendo únicamente la vista de ventas, ordenada por unidades vendidas de forma descendente, con un límite de resultados acotado y por defecto. SHALL no devolver productos con unidades vendidas negativas; un producto con cero unidades vendidas SHALL seguir apareciendo, de modo que una reversión que deje el saldo negativo no aparezca en el ranking, pero una que lo deje en cero sí.

#### Scenario: Más vendidos devuelve el ranking
- **WHEN** un cliente consulta los más vendidos
- **THEN** responde 200 con los productos ordenados por unidades vendidas de forma descendente
- **AND** cada resultado incluye el identificador de producto, las unidades vendidas, las reservadas y la fecha más reciente de los eventos aplicados

#### Scenario: Un producto con unidades negativas no aparece en el ranking
- **WHEN** un reembolso deja las unidades vendidas de un producto en negativas
- **THEN** ese producto no aparece en la consulta de más vendidos
- **AND** los demás productos conservan su posición por unidades vendidas descendentes

#### Scenario: Límite inválido se rechaza
- **WHEN** un cliente consulta los más vendidos con un límite fuera del rango permitido
- **THEN** responde 400 con un ProblemDetail de tipo `https://api.master-acdc.dev/problems/invalid-limit`
- **AND** la vista queda sin cambios

### Requirement: Datos personales no mapeados

El mensaje que el sistema deserializa SHALL no mapear el identificador ni el nombre del cliente, aun cuando el evento los incluya.

#### Scenario: El mensaje ignora los datos personales
- **WHEN** el sistema deserializa un evento de creación que incluye el identificador y el nombre del cliente
- **THEN** el mensaje resultante no contiene ninguno de esos dos campos

### Requirement: Reembolso proyectado como reversión de la venta
El sistema SHALL, al consumir un evento de reembolso, decrementar las unidades vendidas de cada producto en la cantidad de su línea, dejando las unidades reservadas sin cambios. La vista SHALL admitir un saldo de unidades vendidas negativo como suma conmutativa de los eventos del topic; SHALL no aplicar un suelo que oculte el desajuste.

#### Scenario: El reembolso revierte la venta
- **WHEN** llega un evento de reembolso con líneas de productos y cantidades
- **THEN** las unidades vendidas de cada producto disminuyen en la cantidad de su línea
- **AND** las unidades reservadas no cambian

### Requirement: Fallos inesperados de ventas con presupuesto acotado

El consumidor SHALL permitir tres reintentos de fallos inesperados por registro, adicionales al intento inicial, con esperas de 100, 200 y 400 ms; al agotarlos SHALL enviar el evento al DLT y continuar su partición. El presupuesto SHALL ser independiente por consumidor, SHALL acumularse aunque cambie el tipo de fallo y SHALL no consumirse ni reiniciarse durante fallos de infraestructura.

#### Scenario: Fallo inesperado de ventas va al DLT tras tres reintentos y continúa la partición
- **GIVEN** un evento válido que falla inesperadamente antes de escribir, seguido de otro válido en la misma partición
- **WHEN** el primer evento falla en el intento inicial y en sus tres reintentos
- **THEN** se entrega al DLT de pedidos tras las esperas de 100, 200 y 400 ms
- **AND** el segundo evento se proyecta después de confirmar esa entrega
- **AND** el evento fallido no modifica la vista, el pedido ni el stock

#### Scenario: Cambiar de fallo inesperado de ventas no reinicia los reintentos
- **WHEN** un mismo registro alterna distintos fallos inesperados sin alcanzar una proyección correcta
- **THEN** termina en el DLT al fallar por cuarta vez, sin obtener un presupuesto nuevo por cambiar el fallo
- **AND** el tratamiento del rechazo no modifica pedido ni stock

#### Scenario: Infraestructura intercalada en ventas conserva el presupuesto de inesperadas
- **GIVEN** un registro que ya ha fallado inesperadamente dos veces
- **WHEN** sufre una indisponibilidad de infraestructura durante más de cuatro intentos y después vuelve a fallar inesperadamente
- **THEN** durante la indisponibilidad sigue pendiente, sin ir al DLT ni avanzar su partición
- **AND** al volver los fallos inesperados usa la espera pendiente de 400 ms y el siguiente fallo inesperado agota el presupuesto
- **AND** no se modifican pedido ni stock por los reintentos o el rechazo

### Requirement: Entrega confirmada al DLT de ventas

El consumidor SHALL conservar pendiente cualquier veneno o inesperada agotada mientras el DLT no confirme su recepción. SHALL reintentar la entrega sin límite, sin confirmar el offset ni avanzar a mensajes posteriores de su partición; SHALL conservar origen, clave y contenido recuperable y SHALL no reiniciar el presupuesto agotado de inesperadas.

#### Scenario: DLT de ventas indisponible conserva el evento y bloquea el avance
- **GIVEN** un veneno o un evento con reintentos inesperados agotados y otro válido detrás en la misma partición
- **WHEN** el DLT no confirma la entrega
- **THEN** el offset no avanza y el evento posterior no se proyecta
- **AND** se sigue intentando conservar el evento en el DLT sin modificar pedido ni stock
- **WHEN** el DLT vuelve a confirmar
- **THEN** conserva el evento con su origen, clave y contenido recuperable y el consumidor procesa el siguiente

### Requirement: Rechazo libera la reserva proyectada

Catálogo SHALL interpretar OrderRejected v1 como liberación de las cantidades reservadas por OrderPlaced, cualquiera que sea su motivo. SHALL mantener las unidades vendidas, sin consultar otros servicios ni cambiar stock real. La liberación SHALL aplicarse una sola vez por producto y eventId y conservar la suma conmutativa existente ante desorden, sin imponer un suelo al saldo.

#### Scenario: Rechazo libera la reserva de la vista
- **GIVEN** una creación que reservó dos unidades de un producto en la vista
- **WHEN** llega su rechazo con esas dos unidades, incluido el motivo INSUFFICIENT_STOCK
- **THEN** la vista queda con cero unidades reservadas y las vendidas no cambian
- **AND** el rechazo no va al DLT ni modifica el pedido o el stock real

#### Scenario: Rechazo duplicado libera una sola vez
- **WHEN** el mismo OrderRejected se entrega dos veces o se procesa concurrentemente
- **THEN** cada producto registra una única aplicación y una sola liberación de su cantidad
- **AND** las unidades vendidas, el pedido y el stock real quedan sin cambios

#### Scenario: Rechazo anterior a creación converge en la vista
- **WHEN** se procesa OrderRejected y después OrderPlaced del mismo pedido con las mismas líneas
- **THEN** la suma termina con cero unidades reservadas y las unidades vendidas quedan sin cambios
- **AND** no se pierde la liberación aunque el saldo intermedio sea negativo
- **AND** pedido y stock real quedan sin cambios

### Requirement: Contrato de rechazo aceptado sin datos personales

El consumidor de Catálogo SHALL aceptar el ejemplo canónico OrderRejected v1 y campos adicionales compatibles, proyectando solo productos, cantidades e identidad/fecha del evento. SHALL mantener la exclusión del identificador y nombre del cliente y no requerir importe para liberar la reserva.

#### Scenario: Catálogo acepta el ejemplo de rechazo
- **WHEN** se deserializa el ejemplo canónico OrderRejected con campos adicionales
- **THEN** se obtiene una liberación con los productos y cantidades originales, sin requerir importe
- **AND** no se mapean datos personales y el pedido y stock real quedan sin cambios

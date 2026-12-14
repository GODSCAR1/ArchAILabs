# distributed-tracing Specification

## Purpose
Permitir diagnosticar una compra asíncrona mediante una misma traza a través de peticiones, mensajes durables y respuestas, correlacionando errores y logs sin exponer datos personales ni alterar el negocio.

## Requirements

### Requirement: Identidad de servicio y exportación correlacionada

Los cuatro servicios SHALL identificar su telemetría como ordering-service, catalog-service, payments-service y gateway, y muestrear al 100 % las trazas iniciadas localmente. SHALL exportar trazas y logs por OTLP solo cuando el entorno aporte los endpoints de exportación; sin ellos no SHALL exportar nada. Los logs emitidos dentro de un span SHALL conservar su traceId y spanId.

#### Scenario: Servicios exportan con identidad estable
- **WHEN** cada servicio genera una operación trazada y un log dentro de ella con los endpoints de exportación presentes
- **THEN** la telemetría identifica el servicio con su nombre acordado y el log contiene el identificador de esa traza y de ese span
- **AND** los endpoints de trazas y logs llegan por variables de entorno; sin ellas no se exporta nada

#### Scenario: Tests trazan sin exportación de red
- **WHEN** se ejecutan los tests con trazado habilitado y sin endpoints de exportación
- **THEN** la correlación se puede comprobar mediante las cabeceras traceparent y el traceId de los errores, sin enviar trazas ni logs a los destinos OTLP

### Requirement: Continuidad HTTP del checkout

El sistema SHALL extraer y propagar contexto W3C traceparent en sus saltos HTTP instrumentados, conservando el traceId y creando spans propios. SHALL iniciar una traza válida cuando el contexto falte o sea inválido, sin usar cabeceras de trazado como identidad o autorización.

#### Scenario: Creación propaga el identificador por HTTP
- **WHEN** un cliente autenticado crea un pedido válido con POST /api/orders mediante el gateway y un traceparent válido y muestreado
- **THEN** recibe HTTP 202 con Location y ETag originales
- **AND** los spans de gateway, Pedidos y la consulta a Catálogo comparten el traceId de entrada; las peticiones salientes llevan traceparent válido

#### Scenario: Contexto ausente o inválido inicia una traza válida
- **WHEN** se solicita una consulta pública de producto existente sin traceparent o con un valor inválido
- **THEN** responde HTTP 200 y se genera un traceId válido propagado a la consulta remota
- **AND** el valor inválido no se copia como identificador de traza ni afecta a la autorización

### Requirement: Contexto durable al encolar mensajes

Cada mensaje encolado en un outbox activo SHALL conservar el traceparent del contexto válido actual en la misma transacción que el mensaje y el efecto local. El contexto SHALL ser metadato de transporte, sin ampliar los payloads de negocio. Una escritura sin contexto SHALL seguir siendo válida.

#### Scenario: Contexto y mensaje se confirman juntos
- **WHEN** se registra un evento, comando o respuesta durable dentro de una operación trazada
- **THEN** quedan conservados juntos el mensaje y su contexto original
- **AND** si la transacción se revierte, ninguno queda publicable y pedido y stock conservan su estado anterior

#### Scenario: Mensajes anteriores siguen publicándose
- **WHEN** se publica un mensaje pendiente anterior a la incorporación del trazado, sin contexto almacenado
- **THEN** sigue siendo publicable, conserva contenido e identidad y obtiene una nueva traza válida
- **AND** los mensajes ya publicados no se vuelven a encolar y el histórico se conserva

### Requirement: Publicación y consumo continúan la traza original

Todos los productores y consumidores activos SHALL observar sus operaciones. Al publicar un mensaje durable con contexto válido, el sistema SHALL usarlo como padre, enviar traceparent con su traceId y permitir al consumidor continuar esa traza. SHALL aislar contextos entre mensajes y conservar entrega al menos una vez, claves, orden, ACK y deduplicación existentes.

#### Scenario: Relay ajeno no sustituye la traza de origen
- **WHEN** un publicador con una traza propia procesa un mensaje guardado desde otra traza
- **THEN** el registro enviado lleva traceparent de la traza guardada, y el span productor y el span consumidor comparten ese traceId
- **AND** la traza propia del publicador queda restaurada después de enviar

#### Scenario: Reenvío conserva correlación e identidad
- **WHEN** un envío se confirma pero falla el marcado durable y se vuelve a publicar
- **THEN** ambos registros conservan identidad de mensaje y traceId original, aunque tengan spans de envío distintos
- **AND** el reenvío no añade efectos de negocio sobre pedido, stock o dinero

#### Scenario: Lote de trazas distintas no mezcla contextos
- **WHEN** un publicador procesa mensajes de dos trazas diferentes y después uno sin contexto, o con contexto inválido
- **THEN** cada mensaje con contexto válido conserva su traceId, y el restante inicia una traza nueva sin heredar ninguna de las anteriores ni la del planificador

#### Scenario: Compra completa conserva una sola traza
- **WHEN** POST /api/orders acepta con HTTP 202 una compra que posteriormente termina correctamente
- **THEN** comparten traceId el gateway, Pedidos, Catálogo, los comandos y respuestas de reserva y cobro, Pagos, la petición a la pasarela, la confirmación y la facturación
- **AND** el resultado sigue siendo pedido PAID, reserva descontada y factura emitida, sin esperar esos efectos para responder HTTP 202

### Requirement: Errores HTTP correlacionados

Todo ProblemDetail producido por los servicios o el gateway SHALL incluir una extensión traceId válida de 32 caracteres hexadecimales, no todos cero, correspondiente a la traza de la petición. SHALL conservar status, type, campos y cabeceras contractuales. El gateway SHALL reenviar intactos los problemas recibidos, incluido su traceId.

#### Scenario: Error interno provocado devuelve su traza
- **WHEN** una petición falla antes de modificar datos por un fallo interno controlado de prueba
- **THEN** responde HTTP 500 con application/problem+json, type about:blank y traceId coincidente con el span de servidor
- **AND** no expone detalles internos y pedido y stock permanecen sin cambios

#### Scenario: Rechazos de seguridad tienen traza
- **WHEN** se solicita una operación protegida sin bearer
- **THEN** responde HTTP 401 con application/problem+json, type https://api.master-acdc.dev/problems/unauthorized y traceId coincidente con el span de servidor
- **AND** conserva WWW-Authenticate: Bearer y deja pedido y stock sin cambios

### Requirement: Atributos del pago sin datos personales

El span que representa el pago SHALL incluir order.id y payment.method. order.id SHALL identificar el pedido del comando recibido; payment.method SHALL ser card, según la decisión de que hoy la tienda solo cobra con tarjeta. La telemetría SHALL excluir credenciales, tokens, datos personales y cuerpos completos de peticiones o respuestas.

#### Scenario: Captura correlaciona pedido con método card
- **WHEN** Pagos procesa una captura válida
- **THEN** el span del pago pertenece a la traza recibida y contiene order.id del comando y payment.method igual a card
- **AND** sus intentos HTTP permanecen bajo esa operación y la telemetría no contiene datos personales, credenciales ni cuerpos completos

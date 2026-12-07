# Spec Delta

## ADDED Requirements

### Requirement: Rechazo interpretado por resumen y detalle

Resumen y detalle SHALL aceptar OrderRejected v1 antes de habilitar su productor. SHALL traducirlo al estado REJECTED y conservar orderId, aggregateVersion y occurredAt. El detalle SHALL añadir REJECTED al historial con la fecha del evento. SHALL no requerir importe ni proyectar todavía el motivo o sagaId; los datos capturados existentes SHALL permanecer intactos.

#### Scenario: Rechazo actualiza resumen detalle e historial
- **GIVEN** un pedido con snapshot completo y estado PENDING en ambas vistas
- **WHEN** se consume su ejemplo OrderRejected con versión superior
- **THEN** ambas vistas muestran REJECTED con esa versión y el detalle añade una entrada con occurredAt
- **AND** se conservan cliente, nombres y métricas o líneas según la vista
- **AND** no se añaden motivo ni sagaId y pedido y stock quedan sin cambios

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

### Requirement: Consulta del estado rechazado sin exponer el motivo

La API SHALL reconocer REJECTED en el vocabulario de estados y en el filtro existente de listado. El detalle de una vista completa SHALL devolver ese estado sin motivo ni sagaId. SHALL conservar autorización, propiedad y lectura exclusiva de vistas, sin crear endpoints ni cambiar los contratos de escritura al flujo 202 en esta entrega.

#### Scenario: Detalle devuelve estado rechazado sin motivo
- **GIVEN** una vista completa REJECTED visible para el usuario autenticado
- **WHEN** consulta GET `/api/orders/{id}`
- **THEN** responde HTTP 200 con status REJECTED y el resto de campos previos
- **AND** no contiene motivo ni sagaId, no lee datos de escritura del pedido ni consulta Catálogo
- **AND** pedido y stock quedan sin cambios

#### Scenario: Listado acepta el filtro de rechazados
- **GIVEN** vistas completas REJECTED y PENDING visibles para el usuario autenticado
- **WHEN** consulta GET `/api/orders?status=REJECTED`
- **THEN** responde HTTP 200 con solo los resúmenes REJECTED visibles y la forma de respuesta existente
- **AND** no añade motivo ni sagaId y pedido y stock quedan sin cambios

# Spec Delta

## REMOVED Requirements

### Requirement: Fallos futuros de checkout con política común

**Reason**: La restricción temporal de no activar consumidores quedó obsoleta con los participantes y el orquestador de las entregas 3a, 3b y 4a.

**Migration**: Sustituir por «Fallos de checkout con consumidores activos». Conservar los tres destinos de fallos, responsables y política completa; no retirar consumidores ni cambiar mensajes.

## ADDED Requirements

### Requirement: Fallos de checkout con consumidores activos

La documentación SHALL identificar para cada canal de checkout su consumidor activo y destino de fallos con sufijo `-dlt`. SHALL conservar la política común: veneno sin reintentos, infraestructura sin agotamiento, inesperadas con tres reintentos y entrega confirmada al destino de fallos antes de avanzar.

#### Scenario: DLT y reintentos quedan definidos con el orquestador activo
- **WHEN** se revisa la topología contractual de checkout
- **THEN** los tres canales tienen destino de fallos, responsable y política común documentados
- **AND** consta la activación del orquestador y de los participantes, sin presentarlos como consumidores futuros

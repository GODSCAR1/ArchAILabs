# Spec Delta

## REMOVED Requirements

### Requirement: Consumidores de rechazo preparados antes del productor

**Reason**: La preparación previa terminó y el productor de rechazo está activo desde 4a. El escenario que prohíbe la publicación productiva contradice el flujo vigente.

**Migration**: Sustituir por «Rechazo compatible con consumidores y productor activos». Mantener el contrato v1, la aceptación aditiva de los cuatro consumidores y su precedencia de despliegue como condición de compatibilidad, no como prohibición permanente de publicar.

## ADDED Requirements

### Requirement: Rechazo compatible con consumidores y productor activos

La documentación SHALL describir el productor activo de OrderRejected desde PENDING y su interpretación por Catálogo, resumen, detalle y ventas diarias. La verificación SHALL validar el ejemplo, su evolución aditiva y su aceptación por los cuatro consumidores. La compatibilidad de los consumidores SHALL preceder a la activación de productores.

#### Scenario: Contrato de rechazo y su productor activo
- **WHEN** se cotejan el contrato de rechazo y su documentación
- **THEN** figuran el productor activo, los cuatro consumidores, sagaId y motivo original en el contenido, y las reglas de interpretación del rechazo
- **AND** la documentación no promete una entrega sin productor; esta comprobación no modifica pedido ni stock

#### Scenario: Consumidores activos aceptan rechazo con campos adicionales
- **WHEN** Catálogo, resumen, detalle y ventas diarias reciben un rechazo válido con campos adicionales en el sobre y contenido
- **THEN** los cuatro lo aceptan conservando su interpretación vigente, sin consultas al productor ni cambios de contrato
- **AND** el pedido y el stock no cambian por interpretar el rechazo; solo se actualizan las vistas de cada consumidor

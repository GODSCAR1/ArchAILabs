# Spec Delta

## REMOVED Requirements

### Requirement: Confirmación conserva importe y origen reales

**Reason**: El requisito combina la confirmación orquestada vigente con una autorización HTTP de Pedidos retirada en 4b. Ya no procede exigir «Confirmación HTTP conserva origen PAYING».

**Migration**: Sustituir por «Confirmación orquestada conserva importe fijado». Conservar los contratos v1 y la lectura de eventos históricos con origen PAYING, sin producir otra vez confirmaciones HTTP ni reescribir el histórico. Mantener intacto el escenario orquestado.

## ADDED Requirements

### Requirement: Confirmación orquestada conserva importe fijado

La confirmación orquestada SHALL publicar origen PENDING y destino PAID con el importe fijado de la compra, sin recalcular ni redondear. SHALL conservar el contrato v1 y los demás datos de la confirmación, aumentar la versión una sola vez y no fabricar un paso de pago iniciado. Los eventos históricos con origen PAYING SHALL seguir siendo compatibles.

#### Scenario: Confirmación orquestada conserva origen e importe
- **WHEN** se acepta el cobro de una compra orquestada con pedido PENDING
- **THEN** se registra un solo OrderConfirmed con fromStatus PENDING, toStatus PAID y fixedAmount igual al total de la compra
- **AND** la versión del pedido aumenta una sola vez y no se añade un evento de entrada en PAYING
- **AND** el stock reservado permanece sin cambios

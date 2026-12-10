# Spec Delta

## MODIFIED Requirements

### Requirement: Simulación configurable por importe
La pasarela externa simulada SHALL seleccionar por importe, mediante su contrato HTTP de captura, aprobación, rechazo, ausencia de respuesta o cobro sin respuesta. Los valores iniciales SHALL ser 10.00, 20.00, 30.00 y 40.00 respectivamente; los demás importes SHALL aprobarse. Los importes SHALL vivir en los stubs de la pasarela simulada y SHALL no alterar la configuración de autorizaciones HTTP.

#### Scenario: Configuración propia selecciona los cuatro comportamientos
- **WHEN** se usan los cuatro importes iniciales y un importe distinto
- **THEN** el participante produce aprobación, rechazo, ausencia de respuesta, cobro sin respuesta y aprobación respectivamente
- **AND** la selección es por igualdad numérica, no por escala decimal

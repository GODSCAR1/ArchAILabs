# Spec Delta

## REMOVED Requirements

### Requirement: Recuperación durable e invariantes de la compra

**Reason**: «Reinicio real con cobro único» se vuelve a especificar en el change 6. «Fallos compensados restituyen stock y dinero» se vuelve a especificar en el change del paso 9. La persona ha decidido diferir ambos escenarios de aceptación integrada en lugar de implementarlos en este cierre.

**Migration**: Retirar este requisito de integración posterior hasta esas entregas, sin afirmar que se haya cumplido. Mantener todos los demás requisitos de esta capacidad, incluidos reconstrucción sin efectos implícitos, compensaciones, estados terminales y atasco observable, y las garantías de persistencia, entrega e idempotencia especificadas para orquestador y participantes. Conservar y ejecutar sus pruebas actuales. Los changes futuros reintroducirán aceptación integrada con pedido PAID, saldo de stock y cobro neto reales; ninguna prueba de reconstrucción aislada contará como reinicio integrado.

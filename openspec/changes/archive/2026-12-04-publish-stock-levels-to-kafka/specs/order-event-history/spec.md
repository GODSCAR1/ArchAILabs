# Spec Delta

## MODIFIED Requirements

### Requirement: Compatibilidad del contrato y de los efectos existentes
El sistema SHALL conservar los cuerpos y efectos de comandos, lista y detalle existentes. Los nuevos datos de eventos de confirmación y cancelación SHALL ser aditivos y opcionales para sus consumidores, conservando los campos previos. La publicación de stock SHALL salir del cambio de saldo (reserva al crear, liberación al cancelar), no de la confirmación, y la liberación por cancelación SHALL seguir funcionando sin consumir el nuevo historial.

#### Scenario: Caracterización de lista y detalle en cuatro estados no cambia
- **GIVEN** pedidos visibles en PENDING, PAID, CANCELLED y REFUNDED con fixtures y respuestas esperadas fijados antes del cambio
- **WHEN** se consulta GET `/api/orders?status=<estado>` y GET `/api/orders/{id}` para cada estado
- **THEN** cada respuesta es HTTP 200 y coincide con el JSON caracterizado, sin campos añadidos o eliminados
- **AND** el detalle conserva los nombres actuales y catalogAvailable; pedidos, historial y stock no cambian por las lecturas

#### Scenario: Confirmación y cancelación conservan sus efectos anteriores
- **WHEN** se confirma con autorización un pedido y después su propietario lo cancela
- **THEN** ambos comandos responden HTTP 200 con sus cuerpos existentes
- **AND** la confirmación conserva sus efectos (PAID y evento) sin publicar stock y la cancelación libera su reserva una sola vez
- **AND** sus consumidores siguen disponiendo de los campos previos aunque no conozcan los datos opcionales nuevos

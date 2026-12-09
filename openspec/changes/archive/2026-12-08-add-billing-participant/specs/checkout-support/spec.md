# Spec Delta

## ADDED Requirements

### Requirement: Soporte interpreta espera de factura desde progreso publicado

El soporte SHALL mostrar el último progreso v1/v2 proyectado, incluidos espera de factura, plazo y retries publicados, sin consultar escritura. SHALL distinguir pedido PAID de compra todavía ISSUING_INVOICE. Con historia acotada, retries SHALL significar el último contador publicado, no cada intento actual. El detalle del cliente y las autoridades SHALL permanecer sin cambios.

#### Scenario: Soporte muestra pedido pagado con factura pendiente
- **GIVEN** un detalle completo PAID y un progreso v2 de solicitud de factura ya proyectado
- **WHEN** SUPPORT o ADMIN consulta GET `/api/orders/{id}/support`
- **THEN** recibe HTTP 200 con pedido PAID y SAGA ISSUING_INVOICE, retries cero y plazo proyectado
- **AND** el cliente propietario obtiene HTTP 200 en GET `/api/orders/{id}` con el mismo cuerpo de detalle previo, sin estado de factura ni sagaId
- **AND** ambas lecturas dejan pedido, stock, dinero y comandos sin cambios

#### Scenario: Aviso proyectado no inventa intentos ni historia
- **GIVEN** un progreso de aviso por tres vencimientos proyectado y reintentos posteriores aún no publicados
- **WHEN** SUPPORT consulta GET `/api/orders/{id}/support`
- **THEN** recibe HTTP 200 con retries tres y el plazo del último progreso publicado, sin prometer contador o plazo vivos
- **AND** la historia solo contiene solicitud y aviso una vez, sin rellenar los reintentos intermedios ni consultar escritura; pedido y stock permanecen sin cambios

#### Scenario: Emisión proyectada conserva contador final y tolera histórico mezclado
- **GIVEN** historia v1/v2 y un progreso v2 de factura emitida con cinco reintentos
- **WHEN** se proyecta también un progreso antiguo y SUPPORT consulta GET `/api/orders/{id}/support`
- **THEN** recibe HTTP 200 con SAGA COMPLETED sin plazo y retries cinco, manteniendo PAID y la historia deduplicada
- **AND** no reconstruye ni modifica la SAGA de escritura, el pedido, el stock o el dinero ni genera comandos de factura

# Proposal

## Why

El paso 9 del lab S22 pide comprobar que las compras completadas consumen exactamente su stock e importe y que las fallidas restituyen ambos saldos. Las respuestas simuladas de los IT de Pedidos no miden dinero: falta cerrar el compromiso de `close-checkout-spec-trace` con movimientos del participante real de Pagos.

## What Changes

- Medir por entrada HTTP cinco caminos con Inventario y payments-service reales: compra completada, stock insuficiente, pago rechazado y timeouts de Inventario y de Pagos que sí cobró. Registrar SAGA, pedido, stock disponible y cobrado menos devuelto.
- Recuperar en `checkout-saga` el escenario literal «Fallos compensados restituyen stock y dinero» mediante cien compras reproducibles de resultados mixtos, comprobando saldos por compra y agregados, estados terminales y ausencia de COMPENSATION_STUCK.
- Usar la pasarela **simulada, no bancaria**, de payments-service; medir sus movimientos durables, no deducir el neto de mensajes o estados.
- Ejecutar Pagos como proceso hijo con el mismo JDK y las conexiones mapeadas de los IT existentes, sin otro contexto de Spring en la JVM de tests. Empaquetar el JAR antes de los IT y comprobar su existencia y mtime antes de arrancarlo.
- Provocar los timeouts con reloj inyectado y job directo, sin esperas de negocio reales ni cambios de producción.
- Añadir evidencia y duración real de arranque y cien compras en `docs/lab-s22.md` durante la implementación. Para «Reinicio a mitad», citar únicamente la evidencia real ya registrada del 6a: no repetir el drill ni crear Compose.
- Dejar en `person/` únicamente la propuesta PERSONA de empaquetado previo en `verify-quality.sh --full`. Este encargo crea planificación, no implementa nada.

## Capabilities

### New Capabilities

Ninguna.

### Modified Capabilities

- `checkout-saga`: aceptación integrada de conservación de stock y dinero, cinco caminos medidos y lote reproducible de cien compras. Un único delta; no cambia las transiciones existentes.

## Impact

- Tests de raíz en `src/test/java/com/codeja/master_acdc/ordering/` y soporte exclusivamente de test para frescura del artefacto, ciclo de vida del participante y lectura monetaria.
- Documentación: `docs/lab-s22.md`. No editar las specs principales ni los archivos archivados.
- Única intervención protegida propuesta: preparación del JAR en `verify-quality.sh --full`. No cambios en `.github`, `TestcontainersConfiguration`, `IntegrationTest*` ni `application-test.properties`: bastan los beans y propiedades existentes del contexto común.
- No se requieren dependencias nuevas, cambios de POM, migraciones, contratos HTTP/eventos, puertos entre contextos ni relaciones C4 de producción.
- El CI actual llama a `verify-quality.sh --full`: el empaquetado previo vivirá allí, sin duplicar builds en el workflow ni recortar la suite completa de Pagos.
- Estimación revisada en homelab: 20–60 s de preparación/arranque del proceso y 3–8 min para cien compras (3 min 20 s–9 min en conjunto), sobre la infraestructura común disponible; empaquetado aparte, estimado en 1–3 min. No son resultados medidos; se registrarán los tiempos reales por separado.

## Non-goals

- Cambios de comportamiento de producción. Si una medición descubre un defecto, detenerse y explicarlo antes de corregirlo.
- Factura, nuevas políticas de precios, cancelación con devolución, `handle-stock-shortage-after-payment` y decisiones de hotspots abiertos.
- Nuevo Compose, nueva medición del reinicio o afirmaciones sobre dinero bancario, exactly-once o reproducibilidad del orden de ejecución interno de Kafka.
- Cambiar reglas del harness, ArchUnit, guardianes, PIT, umbrales, supresiones o protecciones. La única propuesta sobre Verify añade la preparación necesaria del artefacto, no modifica sus gates.
- Archivar o sincronizar specs; implementar sin revisión humana y una nueva petición de apply.

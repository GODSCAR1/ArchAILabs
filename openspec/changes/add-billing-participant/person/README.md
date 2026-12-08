# PERSONA — Material protegido propuesto

Estos archivos son planificación, no cambios activos ni autorización al agente para editar destinos.
Primero revisar el change; después aplicar el material humano requerido y solicitar apply
explícitamente. Nada se copia automáticamente desde aquí.

| Propuesta | Destino | Acción humana |
|---|---|---|
| `decisions.md` | Ninguno | Registro aprobado de D1–D7 y división |
| `0022-facturacion-como-participante-de-la-saga.md` | `docs/adr/0022-facturacion-como-participante-de-la-saga.md` | Revisar número libre y publicar ADR; añadir su entrada al índice de ADR |
| `context-map.md` | `docs/domain/context-map.md` | Aplicar bloques de propiedad, módulo y relación 5c |
| Registro OWNER de `context-map.md` | `src/test/java/com/codeja/master_acdc/architecture/TableOwnershipTest.java` | Solo añadir propietarios de dos tablas; no editar reglas ni aserciones |
| `integration-support.md` | `IntegrationTest.java`/`IntegrationTestBeans.java` | Drenado/limpieza comunes; sin contexto nuevo |
| `contracts/issue-invoice.v1.schema.json` | `api/events/issue-invoice.v1.schema.json` | Revisar/publicar archivo nuevo |
| `contracts/issue-invoice.v1.example.json` | `api/events/issue-invoice.v1.example.json` | Publicar ejemplo |
| `contracts/invoice-issued.v1.schema.json` | `api/events/invoice-issued.v1.schema.json` | Revisar/publicar archivo nuevo |
| `contracts/invoice-issued.v1.example.json` | `api/events/invoice-issued.v1.example.json` | Publicar ejemplo |
| `contracts/order-checkout-progressed.v2.schema.json` | `api/events/order-checkout-progressed.v2.schema.json` | Publicar v2 sin modificar v1 |
| `contracts/order-checkout-progressed.v2.example.json` | `api/events/order-checkout-progressed.v2.example.json` | Publicar ejemplo para preparar consumidores |

Copiar después el ejemplo v2 publicado, byte a byte, a
`src/test/resources/events/order-checkout-progressed.v2.example.json` y
`catalog-service/src/test/resources/events/order-checkout-progressed.v2.example.json`.
Los tests de contrato de Billing pueden leer los ejemplos canónicos de raíz; no necesitan otras copias.

La excepción de compatibilidad de Catálogo es solo para OrderCheckoutProgressed v2. Su AGENTS
describe todavía «version distinta de 1» como fallo permanente: confirmar esta excepción específica
antes de implementar; no editar AGENTS aquí. Los demás tipos mantienen el rechazo previo.

## No se solicita cambiar

AGENTS, nuevas reglas ArchUnit/PIT/protect-verify, baselines, scripts, semgrep, POM/dependencias,
application*.properties/yaml, TestcontainersConfiguration, compose.yaml, configuración de errores
Kafka protegida, seguridad o matriz de permisos. Tampoco se modifica api/openapi.yaml: no cambia
la forma HTTP. Si el contrato generado difiere inesperadamente, detenerse y revisar la causa.

La migración Billing crea solo tablas propias (V20 si sigue libre); su número no implica permiso
para editar V19. La migración de plazo/política del coordinador pertenece únicamente al segundo change.

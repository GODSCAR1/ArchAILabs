# Entrega para PERSONA

Nada de esta carpeta está aplicado al proyecto. Los archivos son propuestas revisables del change 6b.

| Destino | Propuesta exacta | Responsable |
|---|---|---|
| `api/events/order-checkout-progressed.v1.schema.json` | `api/events/order-checkout-progressed.v1.schema.json` | PERSONA copia el archivo completo |
| `api/events/order-checkout-progressed.v1.example.json` | `api/events/order-checkout-progressed.v1.example.json` | PERSONA copia el archivo completo |
| `docs/events.md` | `docs-events.md` | PERSONA aplica sustituciones y sección completa |
| `identity/domain/model/Role.java` | `role-permissions.md` | PERSONA añade solo el permiso ADMIN |
| `identity/SecurityMatrixIT.java` | `security-matrix.md` §1 | PERSONA inserta los dos tests |
| `identity/SecurityMatrixSupport.java` | `security-matrix.md` §2 | PERSONA inserta fuentes y enlace al auxiliar |
| `identity/SecurityMatrixCheckoutOperations.java` | `SecurityMatrixCheckoutOperations.java.proposed` | PERSONA añade el auxiliar completo |
| `docs/architecture/workspace.dsl` | `architecture.md` | PERSONA aplica relaciones/comentarios mínimos |
| `api/openapi.yaml` | `architecture.md`, generación con OpenApiExportIT | PERSONA copia generado, nunca YAML manual |

Las rutas Java de permisos y matriz son relativas a `src/main/java/com/codeja/master_acdc/` o `src/test/java/com/codeja/master_acdc/`, respectivamente.

Los ejemplos de consumidor, cuando se añadan durante apply, deben copiar exactamente el ejemplo aprobado de raíz a `src/test/resources/events/` y `catalog-service/src/test/resources/events/`. La tabla contractual de `OrderEventsContractSupport` debe incluir OrderCheckoutProgressed, sin retirar entradas previas ni modificar scripts.

No hace falta editar configuración, IntegrationTest*, TestcontainersConfiguration, TableOwnershipTest, mapa de contextos, ADR, políticas de consumidores, scripts ni gateway. Si aparece esa necesidad durante apply, parar y pedir decisión con contenido exacto adicional, no improvisar una excepción.

No se copian archivos con supresiones aprobadas ni SQL legado con listas blancas. Se entregan inserciones puntuales sobre la matriz y un auxiliar sin supresiones.

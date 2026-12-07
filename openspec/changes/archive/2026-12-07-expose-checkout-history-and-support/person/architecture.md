# PERSONA — mapa y contrato HTTP

## docs/architecture/workspace.dsl

No cambiar claves, vistas, contenedores ni componentes. Aplicar estas sustituciones exactas:

1. Sustituir la relación existente de Atención:

```text
        // src/main/java/com/codeja/master_acdc/ordering/infrastructure/adapters/in/web/OrderSupportController.java
        agente -> tienda.api.pedidos "Consulta pedidos e historial de compra y solicita reembolsos" "HTTP/JSON"
```

2. Inmediatamente después de esa relación, añadir:

```text
        // src/main/java/com/codeja/master_acdc/ordering/infrastructure/adapters/in/web/CheckoutCompensationController.java
        administrador -> tienda.api.pedidos "Consulta historial y relanza compensaciones atascadas" "HTTP/JSON"
```

3. Antes de la relación existente `tienda.api.pedidos -> tienda.mongo`, añadir este comentario, sin duplicar la relación:

```text
        // src/main/java/com/codeja/master_acdc/ordering/infrastructure/adapters/out/readmodel/MongoOrderSupport.java
```

4. Cambiar solo la descripción de `administrador -> tienda.gateway` de `"Gestiona cuentas"` a `"Gestiona cuentas y recupera compras"`. GatewayRoutes ya enruta `/api/orders/**`; no cambiarlo.

No hay nueva relación entre módulos, tabla o frontera: ADR 0013/0014 y mapa de contextos intactos. Regenerar diagramas por export y revisar diff, no editarlos a mano. La validación Structurizr del --full corresponde a PERSONA.

## OpenAPI generado, no un YAML escrito a mano

Los controladores/DTO nuevos y sus anotaciones deben producir:

- GET `/api/orders/{id}/support`: 200 JSON con id/status/history/saga; saga nullable como «sin datos proyectados», no «SAGA inexistente». Documentar consistencia eventual y entradas legadas. 401, 403, 404, 503; 401 con WWW-Authenticate, 503 con Retry-After.
- POST `/api/orders/{id}/checkout/compensation-retry`: sin requestBody; 202 sin content y Location `/api/orders/{id}/support`; 401, 403, 404, 409, 503. Describir ambos types de 409 y el type de almacenamiento de 503, sin mezclar con cancelación.
- `OrderDetailResponse.rejectionReason`: campo nuevo opcional; solo presente en REJECTED si se ha proyectado. No hacer obligatorio ningún campo o parámetro existente ni quitar REQUIRED previos.
- Conservar status PAID y el sobre previo de todas las respuestas existentes.

Durante apply, ejecutar **en homelab**, timeout 2400000 ms:

```bash
bash scripts/remote-run.sh './mvnw -B verify -Dtest=NoUnitTests -Dsurefire.failIfNoSpecifiedTests=false -Dit.test=OpenApiExportIT#should_export_contract_when_documentation_is_enabled -Dspotbugs.skip -Dpmd.skip'
```

Se selecciona solo el método de exportación porque el otro compara contra el contrato publicado aún antiguo. El generado queda en `target/openapi.yaml` remoto. PERSONA lo recupera con el procedimiento del homelab y lo copia, sin edición manual, a `api/openapi.yaml`. Después:

```bash
bash scripts/remote-run.sh './mvnw -B verify -Dtest=NoUnitTests -Dsurefire.failIfNoSpecifiedTests=false -Dit.test=OpenApiExportIT -Dspotbugs.skip -Dpmd.skip'
```

No aceptar un resultado en el que solo se ejecutó el primer método como verificación final. La comparación completa debe quedar verde tras la copia. Spectral y oasdiff en --full humano, sin aceptación nueva de incompatibilidad.

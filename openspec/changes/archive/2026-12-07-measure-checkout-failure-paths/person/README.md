# PERSONA — prerrequisitos protegidos

Esta carpeta contiene **solo la propuesta de empaquetado previo en `verify-quality.sh`**, para revisión y aplicación humana. No autoriza al agente a editar el script, abrir ventanas ni ejecutar la implementación.

## Intervenciones exactas

| Ruta protegida | Cambio mínimo propuesto | Verificación |
|---|---|---|
| `verify-quality.sh` | En `--full`, antes de los IT de raíz, ejecutar `clean package -DskipTests` en payments-service. Conservar todas las suites/gates posteriores | Ejecución limpia de `--full`, arranque de `CheckoutPaymentsParticipantIT` y pipeline completo de Pagos posterior |

Detalle en [build-and-ci.md](build-and-ci.md). El proceso hijo y los helpers de tests se describen en [design.md](../design.md); no necesitan ensamblaje protegido adicional.

## Rutas que no necesitan cambios

- `.github`: CI ya llama al mismo `--full`; no subida nueva de evidencia ni imagen JRE.
- `TestcontainersConfiguration`, `IntegrationTest*` y `application-test.properties`, en raíz y servicios: bastan sus beans y conexiones mapeadas existentes.
- POM, guardianes, ArchUnit, PIT, `protect-verify`, contratos, migraciones y configuración de producción: sin cambios.
- `scripts/remote-run.sh` y Compose: solo se usa remote-run; no cambios ni otro drill.

## Criterio de entrega humana

- Revisar el único diff protegido sin relajar reglas, aserciones ni consumidores; cerrar cualquier ventana antes de `--full`.
- Probar una copia limpia sin `payments-service/target` y una ejecución posterior con contenedores reutilizados. El JAR se reconstruye en ambas; no se aprovecha el de la primera.
- Confirmar que el JAR se empaqueta antes de los IT de raíz y que la suite completa de Pagos sigue corriendo después. No marcar la tarea PERSONA por el mero hecho de existir estos documentos.
- Si hace falta otra ruta protegida, detenerse y justificarla antes de tocarla. No degradar a Pagos simulado ni cambiar la aceptación.

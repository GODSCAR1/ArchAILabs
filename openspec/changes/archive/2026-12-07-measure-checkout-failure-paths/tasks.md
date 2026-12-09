# Tasks

Este checklist es de **implementación futura**, no de creación de artefactos. Todas las casillas permanecen pendientes. El apply exige nueva petición explícita y entrega previa de los prerrequisitos PERSONA; no autoriza al agente a editar rutas protegidas.

## 1. Prerrequisitos PERSONA y frescura del artefacto

- [x] 1.1 PERSONA: añadir únicamente el empaquetado limpio previo de `person/build-and-ci.md` a `verify-quality.sh --full`, sin POM, `.github`, manifiestos o cambios de gates. Verificar en una ejecución limpia de `--full` que Pagos se empaqueta antes de los IT de raíz y que su pipeline completo sigue ejecutándose después; confirmar que `--fast` no exige el JAR.
- [x] 1.2 Añadir al soporte de test la guarda de existencia/mtime respecto a `src/main` y POM, validación de ruta real dentro de `payments-service/target` y mensaje explícito sin skip/fallback. Verificar `CheckoutPaymentsParticipantTest` con archivos temporales, incluyendo fuente/recurso/POM posteriores y ruta que escapa de la base; documentar en `docs/lab-s22.md` el comando focalizado con empaquetado e IT en un único payload remoto.

## 2. Participante real aislado y ciclo de vida

- [x] 2.1 Implementar el helper de proceso hijo con conexiones de beans existentes, Java del mismo JDK y lista fija `[java, "-jar", jarValidado]`, configuración solo por entorno y log en target. Recrear base/rol fijos por JDBC administrativo, dejar migrar al JAR y fijar la frontera de offsets antes de los fixtures. Verificar `CheckoutPaymentsParticipantTest` para argumentos/ruta y `CheckoutPaymentsParticipantIT` para arranque sano/migraciones, históricos excluidos y CAPTURE real de un comando posterior a la frontera; no mover offsets después del primer POST.
- [x] 2.2 Implementar consulta monetaria por el rol propietario, drenaje y cierre en finally/@AfterEach: destroy, espera acotada, destroyForcibly si procede, comprobación de proceso muerto y grupo sin miembros. Verificar en `CheckoutPaymentsParticipantIT` el cierre normal y ante fallo esperado del cuerpo; nunca mocks de BD para queries. Si Semgrep o SpotBugs marcan ProcessBuilder, detenerse e informar sin supresiones.
- [x] 2.3 Documentar en `docs/lab-s22.md` las conexiones existentes, el límite del proceso/credenciales y el único contexto. Verificar contra `CheckoutPaymentsParticipantIT`, `IntegrationTestRulesTest` y `CheckoutCompletedIT`/`CheckoutHttpPaymentContractIT` antes y después de la sesión; sin modificar infraestructura común.

## 3. Cinco caminos medidos y evidencia de tabla

- [x] 3.1 Implementar el helper HTTP de test con respuesta estricta, 202, Location y ETag, productos de una unidad sin descuento y totales independientes del ledger; recorrer éxito, insuficiente y rechazo de pago con participantes reales. Verificar el método de `CheckoutFailurePathsIT` con `@DisplayName("Cinco caminos de checkout conservan los saldos medidos")`, estados/motivos, identidad/líneas/importe y stock/neto por caso.
- [x] 3.2 Completar en ese mismo test ambos timeouts: reserva real con respuesta retenida y CAPTURE real silencioso de 40.00, reloj al deadline persistido y job directo; drenar respuestas pendientes antes de medir. Verificar las cinco filas completas con el mismo `@DisplayName`, CAPTURE/REFUND separados y restitución efectiva; ejecutar `CheckoutTimeoutJobIT`, `CheckoutTimeoutReplyRaceIT` y `PaymentCheckoutSilentIT` como regresión, sin nuevas variantes tardías.
- [x] 3.3 Registrar en `docs/lab-s22.md` las cinco filas **observadas**, fecha/referencia de ejecución y el límite literal «pasarela simulada, no bancaria». Añadir «Reinicio a mitad» solo como referencia a la evidencia previa 6a. Verificar cada cifra contra el informe existente de `CheckoutFailurePathsIT` y la saga histórica documentada; no ejecutar Compose ni el drill.

## 4. Cien compras reproducibles y duración

- [x] 4.1 Crear `CheckoutWorkload` puro con semilla 2209 por defecto, propiedad `checkout.failure.seed` y barajado de veinte casos de cada camino. Verificar `CheckoutWorkloadTest` con `@DisplayName("Una semilla reproduce el plan de cien compras")`, distribución exacta, repetición idéntica y rechazo de semilla inválida antes de efectos.
- [x] 4.2 Implementar un único método de `CheckoutFailurePathsIT` que ejecute las cien compras sin limpieza entre ellas y compruebe al final fórmulas por producto/moneda, neto por compra, estados/motivos y cien terminales sin COMPENSATION_STUCK. Verificar con `@DisplayName("Fallos compensados restituyen stock y dinero")`, ledger real y los esperados adicionales 280 de stock, CAPTURE 2800.00, REFUND 800.00 y neto 2000.00 COP.
- [x] 4.3 Medir arranque del proceso y cien compras con reloj monotónico, registrar en los informes de tests existentes y en `docs/lab-s22.md` semilla/comando y duraciones reales del homelab, indicando infraestructura común fría/reutilizada y empaquetado aparte. Verificar el IT anterior con semilla 2209 y repetir una semilla explícita; contrastar logs/documento con la estimación 20–60 s + 3–8 min, sin nueva subida de evidencia a CI.

## 5. Regresión integrada y revisión

- [x] 5.1 Ejecutar en serie por `scripts/remote-run.sh` los focalizados de `test-plan.md`, todos los IT de ordering/identity/inventory y las regresiones de Pagos Capture/Silent/Restart/Compensation desde su directorio. Verificar informes Failsafe sin fallos/omisiones y ausencia de interferencia por orden de clases; ante un defecto productivo, detenerse y pedir decisión antes de corregir.
- [x] 5.2 Aplicar Spotless, ejecutar Checkstyle/ArchUnit, actualizar el grafo tras cambios de código y ejecutar `bash ./verify-quality.sh --fast` con timeout ≥600 s. Verificar salida en verde y resumirla, sin supresiones ni cambios de reglas; contrastar escenarios y `@DisplayName` mediante trazabilidad existente.
- [x] 5.3 PERSONA: revisar el único diff protegido de Verify, cerrar cualquier ventana y ejecutar `--full`/CI desde un estado limpio. Verificar un solo contexto de IT, ejecución automática de `CheckoutFailurePathsIT` y matrices/cobertura/PIT intactos; registrar resultados en `docs/lab-s22.md`, sin cambiar `.github`.

## Workflow follow-up

- PERSONA revisa la entrega y decide cuándo archivar/sincronizar specs. El agente no lo hace.
- No hay división adicional: una capacidad, dos requisitos añadidos y tres escenarios; ningún delta de participantes, soporte o contratos.

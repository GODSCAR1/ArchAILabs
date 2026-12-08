# Test Plan

Estado: **planificación, ninguna prueba nueva implementada o ejecutada y ninguna medición nueva obtenida**. Solo tests e IT en el homelab mediante `scripts/remote-run.sh`. Docker local no responde y no se usa como alternativa.

## Prerrequisitos

- Revisión de la propuesta y nueva petición explícita de apply.
- PERSONA entrega únicamente el empaquetado previo en Verify propuesto en `person/build-and-ci.md`. No cambios en infraestructura común ni `.github`.
- Cada focalizado que use Pagos empaqueta limpio dentro del **mismo** payload remoto y candado que el IT. El test falla si el JAR falta o su mtime es anterior a `src/main`/POM, sin skip ni fallback.
- Las suites se ejecutan una tras otra. No crear Compose ni repetir el drill 6a.

## Trazabilidad de aceptación

| Scenario exacto | Prueba propuesta | Oráculo |
|---|---|---|
| Cinco caminos de checkout conservan los saldos medidos | `CheckoutFailurePathsIT`, método de tabla | Cinco POST 202, cuerpo estricto, Location/ETag, estados de escritura, stock real y sumas CAPTURE/REFUND desde Pagos |
| Fallos compensados restituyen stock y dinero | `CheckoutFailurePathsIT`, un método con cien iteraciones | Ledger real, saldos por producto, importes fijados y cien terminales tras drenaje |
| Una semilla reproduce el plan de cien compras | `CheckoutWorkloadTest` | Igual lista ordenada con igual semilla; distribución 20×5; semilla inválida rechazada antes de efectos |

Cada prueba usa `@DisplayName` con el nombre literal anterior. No se crean escenarios nuevos para el reinicio ni se modifica el escenario 6a. Los otros contratos de checkout siguen cubiertos por sus IT actuales.

## Niveles y controles pequeños

### Unitarios, sin Spring ni Docker

- `CheckoutPaymentsParticipantTest`: guarda pequeña para JAR ausente/ilegible, obsolescencia por fuente/recurso/POM y JAR vigente; rutas reales que escapan de `payments-service/target` y lista fija de argumentos con Java de `java.home`, `-jar` y ruta validada. Usar archivos temporales, sin tocar fuentes/POM reales ni arrancar Spring/procesos.
- `CheckoutWorkloadTest`: semilla 2209 predeterminada y semilla explícita, repetición idéntica, exactamente cien casos/veinte por camino, todos los caminos permitidos, error claro de semilla inválida y propagación de la semilla al diagnóstico. Un cambio de semilla no garantiza otro resultado de negocio agregado: cambia el orden.
- No clase separada de artefactos, hashes, manifiesto o batería de infraestructura Docker. Las queries se verifican con PostgreSQL real, no mocks.

### Infraestructura con el contexto común

`CheckoutPaymentsParticipantIT` se limita a:

- Proceso hijo saludable, migraciones existentes aplicadas en `payments_checkout_it` y observador autenticado como `payments_checkout_it_owner`, dueño del esquema.
- Comando histórico anterior a la frontera excluido y comando posterior procesado con un CAPTURE real, sin mover offsets después de abrir el caso.
- Cierre normal y ante fallo esperado del cuerpo: `destroy`, espera acotada, escalado forzoso cuando sea necesario y comprobación final de que no quedan proceso vivo ni miembros en `payments-checkout`.

El helper obtiene conexiones de los beans existentes por sus API públicas. Recrear base/rol fijos con JDBC administrativo y sentencias constantes; sin `psql`, credenciales versionadas o generación aleatoria nueva. El JAR aplica sus propias migraciones. No limpiar la base entre las cien compras.

ProcessBuilder recibe solo tres argumentos fijos, sin shell ni interpolación; toda configuración, incluidas credenciales, va por entorno del hijo. Validar el JAR dentro de su base real y redirigir el log a target. **Un hallazgo de Semgrep o SpotBugs en ProcessBuilder detiene el trabajo: informar y esperar decisión, sin supresiones.**

No añadir anotaciones de configuración, spies, `@DirtiesContext` ni beans nuevos. Comparar con los IT antiguos en ambos órdenes como regresión, sin ampliar la batería esencial del participante. Ningún acceso monetario sale de `src/test` ni se usa para fabricar respuestas.

## Tabla de caminos: valores esperados, NO medidos todavía

Una unidad, COP y cinco casos independientes:

| Camino | Importe | SAGA | Pedido | Stock inicial→final | CAPTURE | REFUND | Neto |
|---|---:|---|---|---|---:|---:|---:|
| Compra completada | 100.00 | COMPLETED | PAID | 10→9 | 100.00 | 0.00 | 100.00 |
| Stock insuficiente | 100.00 | FAILED | REJECTED | 0→0 | 0.00 | 0.00 | 0.00 |
| Pago rechazado | 20.00 | FAILED | REJECTED | 10→10 | 0.00 | 0.00 | 0.00 |
| Timeout de Inventario | 100.00 | FAILED | REJECTED | 10→10 | 0.00 | 0.00 | 0.00 |
| Timeout de Pagos que sí cobró | 40.00 | FAILED | REJECTED | 10→10 | 40.00 | 40.00 | 0.00 |

Rechazos: comprobar motivo INSUFFICIENT_STOCK, PAYMENT_DECLINED, INVENTORY_TIMEOUT o PAYMENT_TIMEOUT, identidad/líneas/importe conservados y ausencia de cobro neto. El rechazo es posterior al HTTP 202, no un 4xx/ProblemDetail de creación.

Antes de vencer Inventario, observar stock 9 y respuesta durable retenida. Antes de vencer Pagos, observar CAPTURE 40.00 y ausencia de respuesta de captura. Solo después leer el deadline, adelantar `spiedClock` e invocar `CheckoutTimeoutJob.runOnce()`. No cambiar deadlines con SQL, acortar plazos ni dormir.

Tras cada caso drenar todos los outboxes y los tres grupos. No medir inmediatamente al ver FAILED sin comprobar dinero/stock. En Inventario, entregar también StockReserved retenido, que será tardío por construcción. No inyectar PaymentCaptured tardíos nuevos.

## Lote de cien

- Semilla predeterminada: **2209**. Veinte de cada camino, barajados; una unidad por compra, sin descuentos.
- Cuatro productos del diseño: stocks 100, 100, 100 y 0; precios 100, 20, 40 y 100 COP.
- Cada compra pasa por POST real del contexto y participantes reales; ninguna respuesta Kafka fabricada.
- No limpieza entre compras. Conservar lista de ids y snapshots de los importes fijados y líneas, independientes del ledger.
- Aserciones finales: exactamente cien ids distintos, cien estados terminales, cero COMPENSATION_STUCK, veinte resultados correctos por camino, pedido PAID/REJECTED coherente y saldo por compra/producto/moneda.
- Stock agregado esperado adicional: **280**; CAPTURE agregado **2800.00**, REFUND agregado **800.00**, neto **2000.00 COP**. Las fórmulas principales usan las COMPLETED observadas; los valores cerrados adicionales evitan pasar si todos los casos fallan o desaparece un camino.
- Leer con parámetros y consultas agrupadas por sagaId/producto/moneda; no hacer un consumidor que escanee todo el topic por compra.
- Registrar semilla antes del primer POST y diagnóstico saneado `seed / índice / camino / sagaId / estados / saldos` ante fallo.

## Comandos previstos para la implementación

No ejecutarlos durante esta propuesta. Los nombres de métodos de test seguirán `should_<comportamiento>_when_<condición>`; aquí se seleccionan clases para no depender del nombre interno del método.

Unitarios:

```bash
bash scripts/remote-run.sh 'bash ./mvnw -B test -Dtest=CheckoutWorkloadTest,CheckoutPaymentsParticipantTest -Dsurefire.failIfNoSpecifiedTests=false'
```

IT focalizados y repetición de semilla, con empaquetado limpio en el mismo payload:

```bash
bash scripts/remote-run.sh '(cd payments-service && bash ./mvnw -B clean package -DskipTests) && bash ./mvnw -B verify -Dtest=NoUnitTests -Dsurefire.failIfNoSpecifiedTests=false -Dit.test=CheckoutFailurePathsIT,CheckoutPaymentsParticipantIT,CheckoutCompletedIT,CheckoutHttpPaymentContractIT,CheckoutOrchestratorRestartIT -Dcheckout.failure.seed=2209 -Dspotbugs.skip -Dpmd.skip'
```

Sustituir 2209 por cualquier `long` para repetir esa semilla. La semilla efectiva debe aparecer en `target/failsafe-reports/*CheckoutFailurePathsIT-output.txt` y acompañar cualquier fallo. Los comandos son para la implementación futura, no se ejecutan en esta revisión de planificación.

Regresión obligatoria de Pedidos/Identidad/Inventario, con el mismo empaquetado antes de ejecutar las clases nuevas:

```bash
bash scripts/remote-run.sh '(cd payments-service && bash ./mvnw -B clean package -DskipTests) && bash ./mvnw -B verify -Dtest=NoUnitTests -Dsurefire.failIfNoSpecifiedTests=false -Dit.test="com.codeja.master_acdc.ordering.**.*IT,com.codeja.master_acdc.identity.**.*IT,com.codeja.master_acdc.inventory.**.*IT" -Dspotbugs.skip -Dpmd.skip'
```

Pagos, desde su directorio y sin retocar ese servicio:

```bash
bash scripts/remote-run.sh 'cd payments-service && bash ./mvnw -B verify -Dtest=NoUnitTests -Dsurefire.failIfNoSpecifiedTests=false -Dit.test=PaymentCheckoutCaptureIT,PaymentCheckoutSilentIT,PaymentCheckoutRestartIT,PaymentCheckoutCompensationIT -Dspotbugs.skip -Dpmd.skip'
```

Verificación de cierre de implementación: Spotless, Checkstyle, ArchUnit, `graphify update .` tras modificar código y `bash ./verify-quality.sh --fast` con timeout de al menos 600 s. El `--full` de PERSONA/CI mantiene además las suites completas de servicios y sus gates; los focalizados de Pagos no equivalen a su cobertura completa.

## Evidencia que se entrega

En `docs/lab-s22.md`, solo al ejecutar satisfactoriamente:

- Cinco filas nuevas con los valores observados, fecha, referencia/foto remota, clase ejecutada, cantidad e importe.
- «Pasarela de Pagos simulada, no bancaria; movimientos reales de su participante; Catálogo simulado en la frontera HTTP».
- Sexta fila «Reinicio a mitad»: referencia al 6a ya documentado, fecha 2026-12-07 y saga `4f327f66-c228-42c5-a007-afaa708f5644`, COMPLETED/PAID, stock 10→8 y neto 200.00 COP. No nueva ejecución ni evidencia del binario actual.
- Semilla, distribución, cien estados, fórmulas y sumas medidas; comando exacto de repetición.
- `participant_startup_ms`, `hundred_purchases_ms`, `startup_plus_hundred_ms`, infraestructura común fría/reutilizada y duración Maven separada. Estimación revisada: 20–60 s de preparación/arranque del proceso + 3–8 min de cien compras (3 min 20 s–9 min), empaquetado aparte estimado en 1–3 min. Sustituir por mediciones reales; no presentarla como resultado.
- Log del proceso hijo redirigido a target, saldos/semilla/tiempos en informes de tests existentes. Sin informe adicional ni cambios de subida de evidencia en CI.
- Resultado de cada focalizado/regresión/Verify, con limitaciones o fallos. Un defecto productivo detiene el trabajo y se comunica antes de corregirlo.

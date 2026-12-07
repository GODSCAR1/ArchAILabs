# Design

## Context

Motivación y alcance: `proposal.md`. Referencias normativas: ADR 0021 y `docs/lab-s22-enunciado.md`, paso 7; PAID es el estado real de pedido confirmado, aunque el enunciado diga CONFIRMED.

Hechos comprobados en el repositorio:

- `CheckoutHttpSupport.accepted(2)` usa la entrada HTTP y comprueba 202, cuerpo PENDING estricto, Location y ETag `"1"`. Hereda `CheckoutSupport`, que proporciona stock, relays y lecturas de progreso; no existe `package-info.java` en este paquete de tests.
- El perfil común de tests deja los relays y el job de timeouts con retraso de una hora. Los IT drenan relays explícitamente; no necesitan configurar ni acelerar vencimientos.
- `CheckoutKafka.paymentCaptured` publica la aceptación contractual y espera ACK. `records` lee por clave con grupo de observación independiente; no ejecuta payments-service.
- `CheckoutRepliesListener` consume con grupo `checkout-orchestrator` e id `checkoutRepliesListener`. El registro de listeners de la raíz incluye también Inventario y las proyecciones.
- `IntegrationTest.awaitProjectionConsumers()` espera también el lag del checkout. Invocarlo con listeners parados y respuestas pendientes bloquearía el IT.
- `checkout_command_outbox` conserva los comandos incluso tras publicarse. Permite comprobar una única decisión durable sin confundirla con entrega exactly-once.
- `payments-checkout` ya especifica idempotencia por sagaId. `PaymentCheckoutCaptureIT` prueba captura y duplicados; `PaymentCheckoutRestartIT` reinicia un proceso de Pagos y verifica una captura, una anulación y neto cero. Este último **no** prueba COMPLETED/PAID de ordering.
- `compose.yaml` fija nombres `acdc-*` y publica gateway en 8000. PERSONA corrigió la configuración base de Pagos: ya incluye `SPRING_KAFKA_BOOTSTRAP_SERVERS=kafka:19092` y dependencia de Kafka saludable, necesarias también fuera del drill. Los Dockerfiles copian JAR ya construidos; `compose build` no los compila.

## Goals / Non-Goals

**Goals:**

- Una prueba automática desde HTTP, Kafka y persistencia reales de la raíz, con recuperación garantizada del contexto compartido.
- Un drill reproducible que mate el proceso de Pedidos mientras Pagos puede completar y publicar su respuesta.
- Separar explícitamente decisión durable de captura, movimiento monetario simulado y cargo bancario real.

**Non-Goals:**

- No sustituir la aceptación automática por una prueba manual ni introducir un segundo escenario en el delta.
- No cambiar vencimientos comunes, contratos, relays, listeners de producción o bases de integración.
- No usar tablas de Pagos desde código de ordering: las consultas operativas del drill las realiza PERSONA con el usuario propietario del esquema.

## Decisions

### 1. Un escenario de recuperación, no «Reinicio real con cobro único»

El delta añade solamente «Reinicio de listeners completa la compra con una única solicitud de captura», con `@DisplayName` idéntico en `CheckoutOrchestratorRestartIT`.

No se modifica el requisito de reconstrucción de dominio ni se repone íntegro el requisito eliminado por `close-checkout-spec-trace`. No se recupera el escenario de invariantes del paso 9.

La justificación de cobro único se compone así:

| Evidencia | Qué prueba | Qué no prueba |
|---|---|---|
| IT nuevo de ordering | Tras una interrupción del consumo, la respuesta pendiente lleva a COMPLETED/PAID sin otra decisión durable de captura | No mata la JVM ni ejecuta Pagos |
| `payments-checkout`, «Captura duplicada conserva un solo cobro» | La captura repetida, incluso con otro eventId, conserva un solo movimiento | No reinicia ordering |
| `PaymentCheckoutRestartIT`, «Reinicio conserva la idempotencia y la compensación» | La idempotencia y los movimientos sobreviven al reinicio del proceso de Pagos | Su resultado es compensado, no una compra COMPLETED |
| Drill ejecutado por PERSONA | Proceso de ordering muerto y arrancado, Pagos real del proyecto, COMPLETED/PAID, un movimiento CAPTURE y neto igual al importe | La pasarela sigue siendo simulada; no hay cargo bancario |

La combinación respalda la recuperación e idempotencia del sistema bajo las condiciones ensayadas; no se presenta como un IT end-to-end único ni como demostración de todas las ventanas de caída. `spec-trace` no cambia.

### 2. IT sobre el contexto existente

Clase nueva `CheckoutOrchestratorRestartIT extends CheckoutHttpSupport`; esta herencia reutiliza `CheckoutSupport` y `CheckoutKafka` sin duplicar fixtures de autenticación y precios. Solo se inyecta `KafkaListenerEndpointRegistry` en la subclase, sin anotaciones que alteren el contexto.

Secuencia:

1. Crear con `accepted(2)`; `sagaId = orderId`. Drenar los relays con `settleCheckout()` y esperar CAPTURING_PAYMENT.
2. Comprobar stock 8 sobre 10 iniciales; leer por sagaId el único mensaje `CapturePayment`, su eventId, total 200.00 COP y que esté publicado. Guardar su identidad durable para compararla al final.
3. Obtener los contenedores del registro y sus asignaciones iniciales, comprobando que el listener del orquestador existe y está activo. No se usa reflexión ni cast genérico no comprobado.
4. Entrar en `try` **antes** de `registry.stop()`. Esperar con Awaitility que todos los contenedores estén detenidos.
5. Publicar `PaymentCaptured` con la misma clave y esperar su ACK mediante `CheckoutKafka`. Comprobar CAPTURING_PAYMENT, PENDING y la captura original sin cambios mientras no hay consumidores.
6. En `finally`, ejecutar `registry.start()` y esperar tanto contenedores activos como recuperación de sus asignaciones iniciales. Este bloque cubre excepciones durante `stop`, envío y aserciones. Si la recuperación falla, el IT falla: nunca se da por limpio el contexto solo por haber llamado a `start`.
7. Ya arrancados, esperar COMPLETED/PAID con Awaitility, drenar hasta punto fijo y comprobar una única captura durable con la misma identidad e importe, ausencia de compensaciones, stock 8 y eventos exactamente `order.placed.v1`, `order.confirmed.v1`.

No invocar `settleCheckout()` ni `awaitProjectionConsumers()` entre stop y start. No llamar directamente al caso de uso para sustituir el consumo Kafka. No tocar `spiedClock` ni ejecutar el job de timeouts: este caso no prueba una carrera de vencimiento.

El recuento decisivo es el outbox por sagaId y tipo; una lectura Kafka que retorna al primer mensaje no basta para probar ausencia de nuevas decisiones. La entrega del relay sigue siendo al menos una vez.

Un segundo test de seguridad del fixture, sin escenario nuevo, provoca un `AssertionError` dentro del mismo helper privado de interrupción, usa `assertThatThrownBy` y verifica que los listeners y sus asignaciones quedaron recuperados. Así se ejercita el `finally` sin dejar un test rojo, sin configuración adicional ni producción modificada.

Alternativas descartadas: nuevo contexto Spring, proceso hijo de ordering en el IT y mocks de Kafka. Aumentan coste o no prueban la entrada real solicitada.

### 3. Compose derivado y exclusivo; nunca superponer cambios al stack existente

Se elige `docker compose config --format json` y transformación con Python estándar, no un override dependiente de `!reset`/`!override`. El script se ejecutará **solo por PERSONA**, en el homelab, desde esta copia del repo.

Configuración:

- `COMPOSE_DISABLE_ENV_FILE=1`; archivo base explícito `compose.yaml` y directorio de proyecto explícito. Sin leer `.env`, sin `compose.local.yaml` ni overrides implícitos.
- Comprobar `docker compose version --short` y soporte de `config --format json` antes de mutar recursos. Registrar la versión; si el comando no está disponible, abortar sin fallback al compose original.
- Proyecto fijo `acdc-s22-restart`. Borrar `container_name` de **todos** los servicios y quitar todos sus puertos publicados. Gateway publica únicamente `127.0.0.1` con puerto dinámico, consultado con `compose port`.
- Quitar los `name` explícitos de volúmenes y redes para que Compose les aplique el proyecto; rechazar recursos `external`. Conservar los bind mounts de inicialización y clave JWT, todos de solo lectura; rechazar binds escribibles. No montar sockets ni datos del stack previo.
- Conservar sin modificar la configuración Kafka de Pagos y su dependencia saludable, ya corregidas por PERSONA en `compose.yaml`. El script no las inyecta ni edita el archivo base.
- Solo para el drill, fijar `shop.checkout.payment-timeout=PT5M` con `SPRING_APPLICATION_JSON` en el derivado de ordering: arranque en frío puede superar los 30 s de producción. El job sigue activo; el drill debe acabar antes del plazo y no demuestra recuperación bajo el plazo productivo de 30 s. No reescribir filas ni deadlines.
- La configuración interpolada, que contiene secretos, pasa por stdin a Compose; nunca se imprime ni se guarda en el repositorio.
- Antes de cada operación mutable, verificar que los contenedores seleccionados llevan la etiqueta `com.docker.compose.project=acdc-s22-restart`; no seleccionar por prefijo `acdc-`. No usar `prune`, reset de offsets, borrado de topics, `down -v` ni limpieza global.

El script ofrece `up`, `arm`, `run <sagaId>`, `restore`, `down` y `--self-test`. `up` levanta solo el derivado; `arm` pausa Pagos; `run` comprueba CAPTURING_PAYMENT y captura publicada, mata solo `ordering-service`, reanuda Pagos, espera su captura y respuesta publicada, arranca Pedidos y comprueba el resultado. `restore` despausa Pagos si hacía falta y arranca Pedidos; `down` solo retira los contenedores/red del proyecto del drill, sin borrar volúmenes.

Pausar Pagos **antes** del POST evita la carrera en la que se confirma antes de matar Pedidos. Esperar la captura publicada **antes** de matarlo evita confundir un comando aún pendiente del relay con una respuesta pendiente. `try/finally` de `run` recupera ambos servicios también si falla el drill; ante interrupción entre `arm` y `run`, PERSONA usa `restore`.

Preparación y ejecución documentadas en `docs/lab-s22.md`:

1. PERSONA construye los JAR en el homelab y prepara por entorno las variables exigidas por compose y la clave RSA; no se incluyen valores secretos en documentación.
2. Ejecuta `up`. Anota versión Compose y URL loopback del gateway; prepara un cliente y un producto exclusivos en este stack, con stock conocido y precio que no active los modos de rechazo/silencio de Pagos. No reutiliza un JWT de otro stack.
3. Ejecuta `arm`, inicia por HTTP una compra con ese cliente y anota el id devuelto por el 202. Credenciales y respuesta de login se manejan sin imprimirlas ni guardar cuerpos.
4. Ejecuta `run <id>`. La salida contiene solo proyecto, sagaId, estados y recuentos; jamás tokens, contraseñas ni cuerpos remotos. Comprueba también el stock inicial menos unidades compradas.
5. Pega la salida real y fecha en la sección de evidencia. Hasta entonces la evidencia dice **pendiente de ejecución por PERSONA**, nunca «verificado».
6. Tras conservar evidencia, puede ejecutar `down`; los volúmenes del drill se conservan. Una repetición usa una compra y producto nuevos.

Si la versión, permisos, puertos o recursos del homelab obligaran a usar el stack previo o cambiar el aislamiento, se detiene y se consulta a la persona. Nunca se amplía silenciosamente el alcance a `acdc-*` o `pihole`.

### 4. Reglas de arquitectura

No se añaden relaciones de módulos, componentes C4, puertos ni tablas:

- `ordering.domain.checkout` y `ordering.application` siguen sin Spring/Kafka/HTTP; lo comprueban `domain_is_free_of_frameworks`, `application_is_free_of_frameworks` y `core_does_not_depend_on_http_clients`.
- Pedidos ⇄ Inventario y Pedidos ⇄ Pagos conservan los contratos Kafka de ADR 0021. El IT simula solo la respuesta de Pagos en la frontera, sin importar código de payments-service.
- Las consultas de catálogo continúan desde infraestructura a su contrato publicado. `modules_only_use_the_published_api_of_other_modules`, `ContextMapTest` y `TableOwnershipTest` conservan las fronteras de ADR 0013/0014, con la evolución explícita de ADR 0021.
- Las consultas operativas de PERSONA a Pagos no se convierten en un puerto o acceso de producción desde otro contexto.

No procede modificar `workspace.dsl`: ningún contenedor, componente ni relación cambia. Tampoco procede cambiar guardianes ni sus aserciones.

## Risks / Trade-offs

- [Listeners compartidos detenidos] → `try/finally`, espera de asignación y test de fallo del fixture; suites secuenciales y contexto único.
- [Falso «cobro único»] → IT limitado a decisión durable; garantías de Pagos verificadas por sus IT existentes; drill cuenta movimientos del participante real, cuya pasarela es simulada.
- [Timeout durante arranque manual] → plazo de cinco minutos solo en el derivado y resultado fallido si termina compensando; no falsear ni desactivar el job.
- [Colisión con nombres/puertos/datos previos] → derivado sin nombres globales, ingress dinámico loopback, recursos no externos y comprobación de etiquetas antes de mutaciones.
- [Credenciales en config/logs] → stdin y entorno, errores sin cuerpos ni comandos con secretos y salida de evidencia mínima.
- [Docker o homelab no disponibles] → informar y detener la ejecución; no ejecutar IT en local ni sustituir infraestructuras por mocks.

## Migration Plan

No hay migración de datos ni despliegue de producción. Tras aprobación: añadir el IT, incorporar el script mediante PERSONA y documentar el procedimiento. Ejecutar el IT y toda la regresión de ordering e identity en el homelab; después, secuencialmente, los IT existentes de Pagos citados.

El harness ejecuta `--fast`; PERSONA ejecuta `--full`, el drill y pega la evidencia antes de cerrar su aceptación manual. Si el IT revela un defecto productivo que exige otra decisión o una ruta protegida, detener el apply y pedir revisión, no ampliar este change por su cuenta.

Rollback del trabajo: retirar únicamente los nuevos tests/script y la documentación añadida, sin tocar datos de producción ni contenedores existentes. El drill conserva sus volúmenes y dispone de recuperación explícita de los servicios.

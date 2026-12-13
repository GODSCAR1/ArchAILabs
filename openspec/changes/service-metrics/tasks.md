# Tasks

Solo planificación: las casillas se ejecutan tras revisión humana y una nueva solicitud explícita de apply. Los nombres de tests nuevos son propuestos; deben seguir el paquete del código que prueban. Cada escenario se vincula con `@DisplayName("<título exacto del escenario>")`; métodos `should_<comportamiento>_when_<condición>`.

## 1. Preparación de la zona protegida (hecha por la persona)

- [x] 1.1 PERSONA: los cuatro `pom.xml` con `micrometer-registry-prometheus`, `spring-boot-starter-opentelemetry`, `opentelemetry-logback-appender-1.0`, `spring-boot-starter-actuator-test` y `spring-boot-starter-opentelemetry-test`. Verificación: diffs en la rama.
- [x] 1.2 PERSONA: los `application*` con `health,prometheus`, `management.metrics.tags.application` (ordering-service en la raíz), histogramas HTTP de servidor y cliente, muestreo 1.0 y `observation-enabled` de Kafka. Verificación: diffs en la rama.
- [x] 1.3 PERSONA: el matcher `prometheusOnManagementPort` en las cuatro configuraciones de seguridad y `@AutoConfigureMetrics`/`@AutoConfigureTracing` en las cuatro bases `IntegrationTest`. Verificación: diffs en la rama.
- [x] 1.4 Fijar `management.server.port=0` en las propiedades comunes de test de cada servicio (no en subclases), para que el puerto de gestión sea aleatorio y distinto del principal. Verificación: `ServiceMetricsContractIT` accede a un puerto de gestión real por servicio; el umbral de contextos no sube.

## 2. Separación de gestión y pruebas HTTP

- [x] 2.1 Añadir las pruebas de aislamiento HTTP en `ServiceMetricsContractIT` de los cuatro proyectos con los puertos inyectados. El matcher de seguridad ya está; no se rediseña cadena ni se fabrica 404 ProblemDetail. Verificación: escenarios «Health público», «Prometheus anónimo solo por el puerto de gestión», «El puerto principal no sirve prometheus» y «Otros endpoints de gestión no se exponen».
- [x] 2.2 Adaptar `ActuatorSecurityIT` al nuevo contrato, conservando credenciales reales y las pruebas de API, CSRF y tokens. Si falla una fila de `SecurityMatrixIT` u otro test protegido, apunta el código real que devuelve y detente: lo ajusta la persona. Verificación: `SecurityMatrixIT`, `AuthFlowIT` y escenarios «Basic de operaciones no autentica la API», «Error bearer conserva challenge y formato» y «Error CSRF conserva formato de problema».
- [x] 2.3 Añadir el caso de cero reenvíos a `/actuator/**` en `GatewayProxyIT`, usando JWT válido y verificando todos los destinos WireMock; comprobar el scrape local por el puerto de gestión. Verificación: «Actuator nunca se reenvía» y los escenarios preservados de `gateway-edge`.
- [x] 2.4 Documentar en la tabla operativa del gateway y en la guía que health/prometheus pertenecen a gestión; coordinar con la persona el cambio externo de healthchecks. Verificación: contraste con `GatewayProxyIT` y tests de aislamiento; no editar compose desde este change.

## 3. Adaptador y observación de transiciones

- [x] 3.1 Leer los `package-info.java` afectados; añadir `OrderMetrics`, `PaymentMethod` cerrado y el adaptador Micrometer con sus meters registrados una sola vez. Crear `MicrometerOrderMetricsAdapterTest` con `SimpleMeterRegistry`: nombres, tipos, etiquetas exactas, incrementos, count/sum e histograma configurado, y gauge de fuente variable. Verificación: «Valores de negocio no generan cardinalidad libre» y tests unitarios del adaptador.
- [x] 3.2 Exponer `created_at` existente al cargar `StoredCheckoutSaga` mediante el mapper, preservarlo en actualizaciones y adaptar todos los callers/fakes. No editar V19 ni añadir constructores de compatibilidad. Verificación: mapper unitario y `CheckoutSagaStoreIT` con recarga y actualización que conservan el instante; detenerse si afecta una firma guardiana.
- [x] 3.3 Conectar el puerto en procesamiento de respuestas y timeouts, observando transiciones válidas, captura antes de factura y FAILED por los cuatro motivos de pago. Añadir tests de aplicación con reloj fijo, duplicados, captura tardía y compensación incompleta. Verificación: «Captura aceptada cuenta antes de completar la compra», «Captura duplicada o tardía no vuelve a contar», «Fallo de pago cuenta tras terminar la compensación» e «Inventario y compensación incompleta no cuentan como rechazo de pago».
- [x] 3.4 Registrar la duración de COMPLETED/FAILED desde creación persistida, incluyendo esperas y compensaciones; conservar ese inicio tras recuperación y reintento administrativo. Verificación: tests unitarios de aplicación y `CheckoutMetricsIT` para «Duración sobrevive a la reconstrucción de la SAGA» y «Estados no terminales y duplicados no añaden duración», con reload real y reloj controlado.
- [x] 3.5 Diferir contadores/timer hasta afterCommit en infraestructura y completar el ensamblado por constructor; usar records de dependencias si se superan cinco parámetros. Verificación: `CheckoutMetricsIT` para «Rollback no publica una medición», commit correcto y reentrega/CAS sin doble incremento; ejecutar reglas de capas y tests unitarios de todos los casos de uso afectados.
- [x] 3.6 Añadir a `AGENTS.md` la tabla de cuatro métricas, valores literales cerrados, prohibición de etiquetas libres y semántica acordada, indicando que son telemetría de proceso y que la etiqueta `application` en la raíz es `ordering-service` (no `spring.application.name`). Verificación: correspondencia con `MicrometerOrderMetricsAdapterTest` y escenarios del delta.

## 4. Pendientes agregados sin acceso a persistencia ajena

- [x] 4.1 Implementar contribuciones de conteo locales: ordering cuenta sus dos outboxes, billing el suyo e inventory sus dos outboxes, con COUNT agregado y su predicado (sin EXPLAIN ni índices). Verificación: IT con PostgreSQL real de cada contribución, incluyendo publicados, históricos sin message, pendientes bloqueados por orden y tablas vacías; cada adaptador solo menciona sus propias tablas.
- [x] 4.2 Ensamblar técnicamente las tres contribuciones aprobadas en una fuente agregada del único gauge, sin etiquetas propias ni imports entre adaptadores. Verificación: unitario de suma y gauge, `TableOwnershipTest`/`ContextMapTest` y `ServiceMetricsContractIT` para «El gauge suma pendientes y baja tras publicar», incluyendo las cinco contribuciones.
- [x] 4.3 Documentar los dueños y composición técnica en la guía de métricas junto a la tabla de `AGENTS.md`. Verificación: revisión conforme ADR 0013/0014 y reglas existentes de arquitectura.

## 5. Contratos reales de métricas técnicas y de negocio

- [x] 5.1 Completar `ServiceMetricsContractIT` en los cuatro proyectos con tráfico HTTP entrante/saliente de sus clientes reales y WireMock. Corregir la instrumentación del transporte existente si no produce histogramas, sin alterar resiliencia. Verificación: «Scrape identifica cada servicio» y «Peticiones producen histogramas utilizables», con muestras, count/sum, buckets `le` y rutas parametrizadas.
- [x] 5.2 Enlazar al registro los binders de Resilience4j/HikariCP que no estén autoconfigurados; comprobar circuitos `catalog`, `paymentGateway` y los tres del gateway, más retry `paymentGateway` por `kind`. Verificación: «Scrape contiene las dependencias reales» en los IT correspondientes, con estímulo real y nombres exactos capturados del scrape; regresión de los IT de resiliencia existentes, sin cambiar presupuestos.
- [x] 5.3 Añadir solo el listener de métricas a los `DefaultKafkaConsumerFactory` manuales de ordering, catalog y payments, sin reordenar nada (otro change toca esos ficheros en paralelo); conservar grupos y tratamiento de errores. Verificación: IT con consumidores reales y mensajes procesados que comprueben que la serie exacta de lag aparece asociada al cliente del grupo; no se mide un valor numérico de lag.
- [x] 5.4 Completar el contrato Prometheus de negocio en raíz con capturas, fallos terminales y duración reales. Verificación: «Scrape de negocio permite las consultas del panel», tipos y etiquetas exactas, sufijos `_total`, `_seconds_bucket`, `_count`, `_sum` y gauge; comparar deltas sin limpiar el registro compartido.
- [x] 5.5 Documentar los nombres exactos observados de retry y lag y la matriz de series por servicio en la guía de métricas junto a la tabla de `AGENTS.md`, para que la persona construya el panel. Verificación: nombres copiados de respuestas verificadas por `ServiceMetricsContractIT`, no de supuestos de versión; no editar `observability/`.

## 6. Verificación conjunta del encargo

- [ ] 6.1 Ejecutar unitarios afectados y los tests de contrato de los cuatro proyectos, todos los IT de ordering e identity y los IT afectados de billing/inventory; ejecutar IT de los otros servicios según lo tocado. Verificación: informes Surefire/Failsafe verdes usando `scripts/remote-run.sh` para IT y cualquier test delegado por homelab, secuencialmente; si homelab no responde, detenerse sin ejecutar localmente.
- [x] 6.2 Aplicar formato, actualizar el grafo tras modificar código y ejecutar `bash ./verify-quality.sh --fast` con timeout mínimo 600 s. Verificación: salida verde del Verify sin cambiar reglas, scripts, umbrales ni tests guardianes; registrar cualquier bloqueo de entorno y no presentarlo como aprobación.
- [x] 6.3 Validar el change con `openspec validate service-metrics --strict` y revisar que el diff implementado coincide con el alcance y autorizaciones. Verificación: validación OpenSpec, tests de las secciones anteriores y revisión humana de archivos protegidos; entregar los resultados y las acciones externas de despliegue pendientes.

## Workflow follow-up

- La persona mantiene compose, observability, runbooks, reglas ArchUnit nuevas y verify-quality; coordina scrape interno y healthchecks a 8081.
- La persona revisa el PR, ejecuta el circuito completo requerido y decide el archivado/sincronización de specs. Este change no ejecuta esas acciones.

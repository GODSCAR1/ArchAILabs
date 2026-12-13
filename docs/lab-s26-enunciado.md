# Laboratorio: dashboard de Grafana con latencia, error rate y throughput, con trace de un request real
En este laboratorio vas a dejar el proyecto observable de extremo a extremo: métricas de todos los servicios en Prometheus, un panel de Grafana versionado con las tres medidas que definen la salud de un servicio (throughput, tasa de errores y latencia), dos alertas y trazas distribuidas en Jaeger. Lo pondrás a prueba con el mismo fallo que provocaste en el laboratorio de la Sección 43: esta vez no medirás a mano, sino que lo verás en el panel y seguirás una petición real desde el gráfico hasta su traza y sus logs.

Contexto
El sistema tiene un gateway, catalog-service, ordering-service, payment-service y un consumidor de eventos en Kafka, con los patrones de resiliencia de la Sección 43. Hoy, para saber qué pasó durante la prueba de caos, tuviste que consultar /actuator/circuitbreakerevents y leer logs de cuatro contenedores. No hay una vista común, ni forma de relacionar un error que ve el usuario con lo que ocurrió dentro.

Objetivos
Exponer métricas técnicas y de negocio en todos los servicios, con histogramas de latencia.
Levantar Prometheus, Grafana, Jaeger y Loki con docker compose, provisionados desde el repositorio.
Construir un panel con throughput, tasa de errores y latencia por servicio, más negocio y resiliencia.
Definir dos alertas y comprobar que se disparan.
Conseguir una traza única que cruce HTTP y Kafka, enlazada con logs y respuestas de error.
Diagnosticar un fallo provocado usando solo el panel, las trazas y los logs.
Requisitos previos
Lecciones 1 a 5 de esta sección.
Laboratorio de la Sección 43 terminado (Toxiproxy y el script de carga siguen en el repositorio).
Pasos
1. Métricas en todos los servicios
En cada servicio, incluido el gateway:

Actuator y micrometer-registry-prometheus.
Actuator en un puerto de gestión (management.server.port), con solo health y prometheus expuestos. Comprueba que /actuator/prometheus no es accesible a través del gateway.
Etiqueta común application y histogramas para http.server.requests y http.client.requests (lección 2).
Verifica con curl que cada servicio publica http_server_requests_seconds_bucket y, en ordering-service, las series resilience4j_circuitbreaker_state y hikaricp_connections_active.

2. Métricas de negocio
En ordering-service, a través del puerto OrderMetrics y su adaptador de Micrometer:

Métrica	Tipo	Etiquetas
shop.orders.paid	Counter	method
shop.payments.rejected	Counter	method, reason
shop.checkout.duration	Timer con histograma	method
shop.outbox.pending	Gauge	ninguna
Escribe el test del adaptador con SimpleMeterRegistry y añade la tabla al AGENTS.md.

3. La infraestructura de observabilidad
Crea la carpeta observability/ y añade al compose.yaml Prometheus, Grafana, Jaeger y Loki con las imágenes de las lecciones 3, 4 y 5:

observability/
├── prometheus/
│   ├── prometheus.yml
│   └── rules/shop.yml
├── loki/loki.yaml
└── grafana/
    ├── provisioning/
    │   ├── datasources/datasources.yaml
    │   └── dashboards/shop.yaml
    └── dashboards/shop-overview.json
En datasources.yaml, además de Prometheus, declara Jaeger y Loki con uid fijos y los enlaces de la lección 5 (tracesToLogsV2 en Jaeger, derivedFields en Loki): así saltarás de un log a su traza y de un span a sus logs sin salir de Grafana.

Comprueba: todos los destinos UP en http://localhost:9090/targets, Grafana en http://localhost:3000 con las dos fuentes de datos y Jaeger en http://localhost:16686 y Loki respondiendo en http://localhost:3100/ready.

4. El panel
Construye shop-overview en la interfaz de Grafana, con una variable application (consulta label_values(http_server_requests_seconds_count, application)) y estas filas:

Fila	Gráfico	Consulta (punto de partida)
Negocio	Pedidos pagados por minuto	sum(rate(shop_orders_paid_total[$__rate_interval])) * 60
Negocio	Pagos rechazados por motivo	sum by (reason) (rate(shop_payments_rejected_total[$__rate_interval]))
Negocio	Duración del checkout (p95)	histogram_quantile sobre shop_checkout_duration_seconds_bucket
RED	Throughput por endpoint	sum by (uri) (rate(http_server_requests_seconds_count{application="$application"}[$__rate_interval]))
RED	Tasa de errores	Peticiones con status=~"5.." divididas por el total
RED	Latencia p50, p95 y p99	histogram_quantile sobre http_server_requests_seconds_bucket, agregando por le
Dependencias	Estado de los circuit breakers	resilience4j_circuitbreaker_state por name y state
Dependencias	Reintentos	resilience4j_retry_calls por kind
Recursos	Uso del pool de conexiones	hikaricp_connections_active / hikaricp_connections_max
Recursos	Retraso de los consumidores de Kafka	La métrica de lag del cliente de Kafka
Las consultas son un punto de partida: comprueba el nombre exacto de cada serie en /actuator/prometheus antes de usarla (el sufijo de los contadores, el nombre de la métrica de lag). Pon unidades en todos los ejes.

Exporta el panel como JSON a observability/grafana/dashboards/shop-overview.json, borra el volumen de Grafana, vuelve a levantar el compose y confirma que el panel aparece solo.

5. Alertas
En observability/prometheus/rules/shop.yml:

CheckoutErrorRateHigh: más del 5% de errores 5xx en el pago durante 2 minutos.
PaymentGatewayCircuitOpen: el circuito paymentGateway abierto durante más de 1 minuto.
ServiceDown: up == 0 durante 1 minuto.
Valídalas con promtool check rules (está en la imagen de Prometheus) y escribe para cada una un runbook de diez líneas en docs/runbooks/: qué significa, qué mirar primero en el panel y qué acciones son seguras.

6. Trazas de extremo a extremo
spring-boot-starter-opentelemetry en todos los servicios, con spring.application.name, muestreo al 100% y exportación OTLP a Jaeger.
Observación activada en productores y consumidores de Kafka.
traceparent guardado en outbox_event (con su migración de Flyway) y reenviado al publicar.
traceId en todos los ProblemDetail.
Atributos order.id y payment.method en el span del pago.
Logs exportados por OTLP a Loki (lección 5): appender de OpenTelemetry instalado y management.opentelemetry.logging.export.otlp.endpoint apuntando a Loki.
Comprueba en Jaeger que un pago completo es una sola traza con spans del gateway, ordering-service, catalog-service, payment-service y el consumidor de Kafka. Si ves dos trazas, revisa los tres puntos de corte de la lección 4.

7. Tests
Test	Comprueba
Adaptador de métricas (SimpleMeterRegistry)	Nombres, tipos y etiquetas de las métricas de negocio
Contrato de métricas (integración, con @AutoConfigureMetrics)	/actuator/prometheus contiene las series que usa el panel
Propagación HTTP (WireMock, con @AutoConfigureTracing)	La llamada saliente lleva traceparent con el mismo traceId
Propagación Kafka (Testcontainers)	El registro publicado lleva traceparent; el consumidor continúa la traza
Errores	Un 500 provocado devuelve traceId en el ProblemDetail
Las anotaciones @AutoConfigureMetrics y @AutoConfigureTracing hacen falta porque, en los tests, Spring Boot no configura por defecto la exportación de métricas ni el trazado.

8. El incidente
Lanza el script de carga del laboratorio anterior durante cinco minutos, con el panel proyectado y un intervalo de refresco de 5 segundos. En el minuto 2, añade la latencia de 30 segundos a la pasarela con Toxiproxy. En el minuto 4, elimínala.

Sin mirar los logs de los contenedores ni los endpoints de Actuator, responde en docs/lab-s26.md usando solo el panel:

Pregunta	Respuesta	Gráfico que lo muestra
¿Cuándo empezó el problema y cuándo terminó?		
¿Qué endpoints se vieron afectados y cuáles no?		
¿Cuánto tardó en abrirse el circuito?		
¿Cuántos reintentos hubo y sirvieron de algo?		
¿Se saturó el pool de conexiones?		
¿Cuántos pedidos por minuto se dejaron de pagar?		
¿Se dispararon las alertas? ¿Con cuánto retraso?		
Incluye una captura del panel durante el incidente.

9. De un punto del gráfico a una petición real
Durante el fallo, haz un pago con curl y guarda la respuesta: un 503 con su traceId.
Busca ese traceId en Jaeger. Anota el árbol de spans: cuántos intentos contra la pasarela, cuánto duró cada uno, dónde está marcado el error.
En Grafana (Explore, fuente Loki) filtra los logs de todos los servicios por ese traceId ({service_name=~".+"} | trace_id="<traceId>") y comprueba que cuentan la misma historia.
Repite con un pago después de abrirse el circuito: la traza debe mostrar que no hay ninguna llamada a la pasarela y que la respuesta tarda milisegundos.
Busca en Jaeger, por la etiqueta order.id, la traza de un pago correcto anterior al fallo y comprueba que incluye el consumo del evento en Kafka.
Pega en docs/lab-s26.md las tres trazas (captura o exportación JSON) con una frase que explique qué demuestra cada una.

10. Protege el loop
Capa	Qué añades
Guide	Tabla de métricas, convención de etiquetas y las cuatro reglas de trazado en AGENTS.md; observability/ documentado en el README
Verify (tests)	Los tests del paso 7 en ./verify-quality.sh: el del adaptador de métricas en --fast; los de integración, WireMock y Testcontainers en --pre-push y --full
Verify (configuración)	promtool check config y promtool check rules, y validación del JSON del panel, en ./verify-quality.sh --full
Verify (arquitectura)	ArchUnit: sin io.micrometer ni io.opentelemetry en domain y application
Verify (zona protegida)	observability/prometheus/rules/: un agente no puede relajar una alerta para que deje de dispararse
Pide a un agente que añada un caso de uso nuevo (por ejemplo, el reembolso de un pedido) con su métrica de negocio y su gráfico en el panel, siguiendo el AGENTS.md. Revisa las etiquetas que eligió y si la traza del reembolso está completa.

Criterios de evaluación
Criterio	Peso
Métricas técnicas y de negocio en todos los servicios, con etiquetas acotadas e histogramas	15%
Infraestructura provisionada: docker compose up deja Prometheus, Grafana (con el panel) y Jaeger listos	15%
Panel con throughput, tasa de errores y latencia por percentiles, negocio y resiliencia, con unidades	20%
Alertas válidas, que se disparan al provocar su condición, con runbook	10%
Traza única a través de HTTP, Kafka y el outbox, con traceId en errores	15%
Logs de todos los servicios en Loki con trace_id, y salto de la traza a sus logs y viceversa	5%
Diagnóstico del incidente con el panel y recorrido de una petición real documentados	15%
Tests de métricas y de propagación en el verify	5%
Pistas
Si un destino aparece como DOWN en Prometheus, comprueba el puerto de gestión y que el nombre del servicio en prometheus.yml coincide con el del compose.yaml.
Si histogram_quantile no devuelve nada, falta activar percentiles-histogram para esa métrica o has perdido la etiqueta le al agregar.
Si el panel provisionado aparece vacío, el identificador de la fuente de datos del JSON exportado no coincide con el de la fuente provisionada: fija un uid en datasources.yaml y úsalo en el panel.
Si no ves trazas en Jaeger, revisa el muestreo (10% por defecto) y que el endpoint OTLP incluye la ruta /v1/traces y usa el nombre del contenedor, no localhost, cuando el servicio corre dentro del compose.
Si la traza se corta entre dos servicios, busca un cliente HTTP creado sin el builder autoconfigurado.
Si la alerta del circuito no se dispara, comprueba que el fallo dura más que su for y que el nombre de la instancia coincide con la etiqueta name.
Referencias
[Spring Boot · Metrics](https://docs.spring.io/spring-boot/reference/actuator/metrics.html)
[Spring Boot · Tracing](https://docs.spring.io/spring-boot/reference/actuator/tracing.html)
[Spring Boot · Testing (observabilidad en tests)](https://docs.spring.io/spring-boot/reference/testing/spring-boot-applications.html)
[Prometheus · Querying basics](https://prometheus.io/docs/prometheus/latest/querying/basics/)
[Grafana · Provisioning](https://grafana.com/docs/grafana/latest/administration/provisioning/)
[Grafana · Fuente de datos Jaeger](https://grafana.com/docs/grafana/latest/datasources/jaeger/)
[Jaeger · Getting started](https://www.jaegertracing.io/docs/latest/getting-started/)
[Toxiproxy](https://github.com/Shopify/toxiproxy)
## Adaptación a este repo (decisiones de la persona, 2026-12-12)

- **Nombres de servicio:** `gateway`, `catalog-service`, `payments-service` (no `payment-service`) y `ordering-service` (el proyecto raíz). Hoy la raíz tiene `spring.application.name=master-acdc`. En métricas (etiqueta `application`), trazas (`service.name`) y logs (`service_name` en Loki) ordering tiene que aparecer como `ordering-service`. Antes de cambiar el nombre, comprueba si algo deriva de él (grupos de consumidores de Kafka, client-id, claves de Redis); si cambiarlo rompe algo, pregunta.
- **Puerto de gestión:** `management.server.port=8081` en los cuatro servicios, con solo `health` y `prometheus` expuestos y sin JWT en ese puerto. El 8081 no se publica en el compose: solo Prometheus llega a él por la red interna. Los healthchecks del compose pasan a `http://localhost:8081/actuator/health` (los cambia la persona).
- **Endpoints de exportación (los pone la persona en el compose por variable de entorno):** trazas `http://jaeger:4318/v1/traces`; logs `http://loki:3100/otlp/v1/logs`. En los tests no se exporta nada.
- **Circuit breakers y retries existentes:** `paymentGateway` (circuit breaker, retry y bulkhead en payments-service), `catalog` (circuit breaker en ordering), bulkhead `checkout` y la configuración `gateway-route` del gateway. Las series de Resilience4j tienen que salir con esos nombres en la etiqueta `name`.
- **El pago es asíncrono:** `POST /api/orders` responde 202 y el cobro lo hace payments-service al consumir `payments.checkout-commands` (SAGA, ADR 0021; resiliencia, ADR 0023). La traza única del paso 6 es la del `POST /api/orders` atravesando gateway → ordering → catalog → outbox → Kafka → payments-service → pasarela → respuesta por Kafka → ordering.
- **Fuera del alcance de los changes de OpenCode:** `compose.yaml`, `observability/`, `docs/runbooks/`, `verify-quality.sh` y las reglas ArchUnit nuevas. Los mantiene la persona.

## Semántica de las métricas de negocio (decisión de la persona, 2026-12-12)

- **`method`**: hoy la tienda solo cobra con tarjeta y ni el pedido ni el checkout guardan un método de pago. `method` sale de un enum cerrado `PaymentMethod` en la capa de aplicación de ordering, con un único valor, `card`, que es el que llevan todos los checkouts actuales. No se añade el método al contrato de `POST /api/orders`: el enum es el punto de extensión cuando exista un segundo método.
- **`shop.orders.paid`**: +1 cuando ordering recibe la respuesta `PAYMENT_CAPTURED` de la SAGA (el cobro quedó hecho), no cuando la SAGA termina.
- **`shop.payments.rejected`**: +1 cuando la SAGA termina `FAILED` por un motivo del cobro. `reason` es exactamente el motivo de la SAGA: `PAYMENT_DECLINED` (negocio), `PAYMENT_TIMEOUT`, `PAYMENT_GATEWAY_UNAVAILABLE` o `PAYMENT_CAPACITY_EXCEEDED` (técnicos). Los fallos de inventario (`INSUFFICIENT_STOCK`, `UNKNOWN_PRODUCT`, `INVENTORY_TIMEOUT`) no cuentan aquí. La alerta `CheckoutErrorRateHigh` depende de estos valores literales.
- **`shop.checkout.duration`**: desde que se acepta `POST /api/orders` (la SAGA se crea) hasta que la SAGA llega a un estado terminal (`COMPLETED` o `FAILED`). Se mide con el instante de creación persistido en la SAGA, no con un cronómetro en memoria, para que sobreviva a reinicios y al consumidor de Kafka.
- **`shop.outbox.pending`**: total de filas pendientes de publicar en todas las tablas de outbox de ordering-service que publica un relay hacia Kafka (`outbox_event`, `checkout_command_outbox` y las de billing e inventory que sigan activas). Es un solo número sin etiquetas. La consulta tiene que ser barata, porque se ejecuta en cada scrape (15 s).

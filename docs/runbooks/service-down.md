# Runbook · ServiceDown

**Qué significa:** Prometheus lleva 1 minuto sin poder leer `/actuator/prometheus` de una instancia (`up == 0`). Puede ser que el servicio esté caído o que esté vivo y el puerto de gestión (8081) no responda. Durante ese tiempo los gráficos de ese servicio dejan de mostrar datos, así que ninguna otra alerta suya se dispararía.

**Qué mirar primero:**
1. `docker compose ps`: ¿el contenedor está `healthy`, reiniciando o parado? El healthcheck usa el mismo puerto 8081.
2. *RED* del gateway en `Shop · overview`, filtrado por la ruta del servicio: si sigue habiendo tráfico sin 5xx, el servicio responde y lo que falla es el scrape (puerto de gestión o seguridad).
3. Loki: `{service_name="<servicio>"}` en los últimos minutos (arranque fallido, OOM o migración de Flyway rota).
4. `http://localhost:9090/targets`: el error exacto del scrape (timeout, conexión rechazada, 401/403).

**Acciones seguras:** reiniciar **solo** ese contenedor (`docker compose restart <servicio>`) si está parado o colgado. Si el scrape devuelve 401/403, el puerto de gestión quedó detrás de la seguridad: corregirlo en el código, nunca exponer Actuator por el gateway.

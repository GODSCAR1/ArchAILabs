# master-acdc — com.codeja.master_acdc
Proyecto base del Máster Arquitecto con IA (CodeJa), con AC/DC (Guide → Verify → Solve).
**Antes de proponer cualquier cambio, humano o agente, lee [AGENTS.md](AGENTS.md).**
Verificación: `./verify-quality.sh --fast` (local) / `--full` (CI).
Tras clonar: `lefthook install` para activar el pre-commit (formato, estilo, specs y secretos).
Requisitos: Java 25, jq, Git Bash (Windows).

## Observabilidad (lab S26)
`docker compose up` levanta también Prometheus, Grafana, Jaeger y Loki, provisionados desde `observability/`:
scrape de `/actuator/prometheus` por el puerto de gestión 8081 (interno), reglas de alerta con su test de
`promtool`, fuentes de Grafana con uid fijos y el panel `Shop · overview` (`observability/grafana/dashboards/`).
Las interfaces solo escuchan en el loopback del host; en el homelab, por túnel SSH. Cómo levantarlo, el
incidente y el recorrido de una petición real: [docs/lab-s26.md](docs/lab-s26.md). Métricas: [docs/metrics.md](docs/metrics.md).
Runbooks de las alertas: [docs/runbooks/](docs/runbooks/).

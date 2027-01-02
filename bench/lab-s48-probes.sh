#!/usr/bin/env bash
# Lab S48 paso 3: probes sin dependencias en liveness y apagado ordenado con una petición en curso.
# Requisitos: docker y los cuatro JAR empaquetados, en el homelab; variables del stack en
# ~/.acdc-secrets/compose.env.sh. Uso: bash bench/lab-s48-probes.sh
# La petición lenta no necesita un endpoint de prueba: un login cuyo cliente manda medio cuerpo, espera 8 s y
# manda el resto. El hilo de Tomcat está leyendo el cuerpo, así que la petición sigue en curso durante el stop.
# (Bloquear user_account no sirve: identity fija lock_timeout = 2s y responde 503.)
set -euo pipefail
cd "$(dirname "$0")/.."
export COMPOSE_DISABLE_ENV_FILE=1
# shellcheck disable=SC1091
[[ -f "$HOME/.acdc-secrets/compose.env.sh" ]] && source "$HOME/.acdc-secrets/compose.env.sh"

FAILS=0
check() { # descripción esperado obtenido
  if [[ "$3" == "$2" ]]; then echo "  OK    $1: $3"; else echo "  FALLA $1: esperaba $2, salió $3"; FAILS=$((FAILS + 1)); fi
}
probe() { # código HTTP del grupo. Hikari espera hasta 30 s por una conexión: de ahí los 45
  docker compose exec -T ordering-service bash -c \
    "exec 3<>/dev/tcp/127.0.0.1/8081 && printf 'GET /actuator/health/$1 HTTP/1.0\r\nHost: localhost\r\n\r\n' >&3 && timeout 45 head -n 1 <&3" \
    | tr -d '\r' | cut -d' ' -f2
}

echo "▶ Stack"
docker compose up -d --build --wait --wait-timeout 300 ordering-service > /tmp/s48-up.log 2>&1 \
  || { tail -40 /tmp/s48-up.log; exit 1; }
CID=$(docker compose ps -q ordering-service)
IP=$(docker inspect -f '{{range .NetworkSettings.Networks}}{{.IPAddress}}{{end}}' "$CID")
call() { # ruta json pausa-a-mitad-del-cuerpo → "código segundos"
  python3 - "$IP" "$@" <<'PY'
import socket
import sys
import time

ip, path, body, pause = sys.argv[1], sys.argv[2], sys.argv[3].encode(), float(sys.argv[4])
start = time.time()
try:
    with socket.create_connection((ip, 8080), timeout=45) as conn:
        conn.sendall((f"POST {path} HTTP/1.1\r\nHost: ordering-service\r\nContent-Type: application/json\r\n"
                      f"Content-Length: {len(body)}\r\nConnection: close\r\n\r\n").encode() + body[:10])
        time.sleep(pause)
        conn.sendall(body[10:])
        line = conn.makefile("rb").readline().decode().split()
    print(line[1] if len(line) > 1 else "sin-respuesta", round(time.time() - start, 1))
except OSError as error:
    print(f"corte:{type(error).__name__}", round(time.time() - start, 1))
PY
}

echo "▶ 1. Todo arriba"
check "liveness" 200 "$(probe liveness)"
check "readiness" 200 "$(probe readiness)"

echo "▶ 2. PostgreSQL parado"
docker compose stop postgres > /dev/null 2>&1
check "liveness" 200 "$(probe liveness)"
check "readiness" 503 "$(probe readiness)"

echo "▶ 3. PostgreSQL de vuelta, sin reiniciar el servicio"
docker compose up -d --wait postgres > /dev/null 2>&1
CODE=000
for _ in $(seq 1 12); do CODE=$(probe readiness); [[ "$CODE" == 200 ]] && break; sleep 5; done
check "readiness" 200 "$CODE"
check "mismo contenedor, reinicios" 0 "$(docker inspect -f '{{.RestartCount}}' "$CID")"

echo "▶ 4. Apagado ordenado con un login en curso"
USER_JSON="{\"email\":\"lab48-$(date +%s)@example.invalid\",\"password\":\"Lab48-$(date +%s%N)-x\"}"
read -r CODE _ <<< "$(call /api/auth/register "$USER_JSON" 0)"
check "registro" 201 "$CODE"
call /api/auth/login "$USER_JSON" 8 > /tmp/s48-login.txt &
LOGIN=$!
sleep 2
START=$(date +%s)
docker compose stop ordering-service > /dev/null 2>&1
STOP=$(($(date +%s) - START))
wait "$LOGIN" || true
read -r CODE SECS < /tmp/s48-login.txt || true
check "login en curso durante el stop" 200 "${CODE:-sin respuesta}"
echo "        tardó ${SECS:-?} s; el stop, $STOP s (gracia: 40 s)"
check "salida del contenedor (143 = SIGTERM, 137 = SIGKILL)" 143 "$(docker inspect -f '{{.State.ExitCode}}' "$CID")"
docker logs --since "$START" "$CID" 2>&1 | grep -oiE "(Commencing graceful|Graceful) shutdown.*" | sed 's/^/        /' \
  || echo "        (sin líneas de graceful shutdown en el log)"

docker compose up -d --wait ordering-service > /dev/null 2>&1
echo
[[ $FAILS == 0 ]] && echo "RESULTADO: todo OK" || { echo "RESULTADO: $FAILS fallos"; exit 1; }

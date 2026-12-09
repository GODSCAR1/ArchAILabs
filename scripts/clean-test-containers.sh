#!/usr/bin/env bash
# scripts/clean-test-containers.sh — borra los contenedores de Testcontainers que ya no sirven.
#
# Uso: bash scripts/clean-test-containers.sh [--dry-run] [--all]
#   (sin opciones)  contenedores de worktrees que ya no existen y los reutilizables sin la etiqueta
#                   acdc.worktree (anteriores al lab S22)
#   --all           todos los de Testcontainers (el siguiente Verify vuelve a crear los que necesite)
#   --dry-run       solo muestra lo que borraría
#
# Con ACDC_REMOTE_VERIFY actúa en ese host (el homelab) y además retira allí las copias de los
# worktrees que ya no existen en este equipo. Sin la variable, actúa en el Docker local.
# Nunca toca contenedores que no sean de Testcontainers (compose, pihole…). Solo la persona edita
# este archivo.
set -euo pipefail
# El host sale de ACDC_REMOTE_VERIFY o, si no existe, de ~/.acdc-remote-verify (una línea).
if [[ -z "${ACDC_REMOTE_VERIFY:-}" && -f "$HOME/.acdc-remote-verify" ]]; then
  ACDC_REMOTE_VERIFY=$(tr -d '\r\n[:space:]' < "$HOME/.acdc-remote-verify")
  export ACDC_REMOTE_VERIFY
fi

DRY=0
ALL=0
for arg in "$@"; do
  case "$arg" in
    --dry-run) DRY=1 ;;
    --all) ALL=1 ;;
    *) echo "uso: scripts/clean-test-containers.sh [--dry-run] [--all]" >&2; exit 64 ;;
  esac
done

# Worktrees vivos en este equipo (nombre de carpeta), para retirar sus copias en el homelab.
LIVE=$(git worktree list --porcelain | sed -n 's/^worktree //p' | while read -r p; do basename "$p"; done | tr '\n' ' ')

CLEAN=$(cat <<'SCRIPT'
set -euo pipefail
DRY=$1; ALL=$2; BASE=$3; LIVE=" $4 "
run() { if [[ "$DRY" == 1 ]]; then echo "  (dry-run) $*"; else "$@"; fi; }
# Copias que se retiran en esta pasada: en --dry-run siguen en disco, pero sus contenedores también se
# borrarían.
GONE=" "
if [[ -n "$BASE" && -d "$HOME/$BASE/repo.git" ]]; then
  echo "▶ Copias de worktrees en $HOME/$BASE"
  for dir in "$HOME/$BASE"/*/; do
    name=$(basename "$dir")
    [[ "$name" == repo.git ]] && continue
    if [[ "$LIVE" != *" $name "* ]]; then
      echo "  $name: el worktree ya no existe en el equipo de la persona"
      GONE+="$HOME/$BASE/$name "
      run git -C "$HOME/$BASE/repo.git" worktree remove --force "$HOME/$BASE/$name"
      run rm -f "$HOME/$BASE/$name.lock"
    fi
  done
  run git -C "$HOME/$BASE/repo.git" worktree prune
fi
echo "▶ Contenedores de Testcontainers"
freed=0
# Separador "|": con tabuladores, read junta los campos vacíos (la etiqueta que falta) y desplaza el resto.
while IFS='|' read -r id worktree name image; do
  [[ -z "$id" ]] && continue
  if [[ "$ALL" == 1 ]]; then
    reason="--all"
  elif [[ -z "$worktree" ]]; then
    reason="sin etiqueta acdc.worktree (anterior al lab S22)"
  elif [[ ! -d "$worktree" || "$GONE" == *" $worktree "* ]]; then
    reason="su worktree ya no existe ($worktree)"
  else
    continue
  fi
  echo "  $name ($image): $reason"
  run docker rm -f -v "$id" >/dev/null
  freed=$((freed + 1))
done < <(docker ps -a --filter label=org.testcontainers=true \
  --format '{{.ID}}|{{.Label "acdc.worktree"}}|{{.Names}}|{{.Image}}')
echo "  $freed contenedor(es)$([[ "$DRY" == 1 ]] && echo ' se borrarían' || echo ' borrados')"
[[ "$DRY" == 1 ]] || docker ps -a --filter label=org.testcontainers=true --format '  queda: {{.Names}} ({{.Image}}) {{.Label "acdc.worktree"}}'
SCRIPT
)

if [[ -n "${ACDC_REMOTE_VERIFY:-}" ]]; then
  echo "▶ Limpieza en $ACDC_REMOTE_VERIFY"
  ssh -o BatchMode=yes "$ACDC_REMOTE_VERIFY" bash -l -s -- "$DRY" "$ALL" "${ACDC_REMOTE_DIR:-acdc}" "'$LIVE'" <<<"$CLEAN"
else
  echo "▶ Limpieza en el Docker local"
  bash -s -- "$DRY" "$ALL" "" "$LIVE" <<<"$CLEAN"
fi

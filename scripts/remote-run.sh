#!/usr/bin/env bash
# scripts/remote-run.sh — ejecuta un comando en otra máquina (el homelab) sobre el estado exacto de
# este worktree: commits, cambios sin commit y archivos nuevos (respeta .gitignore).
#
# Uso:
#   bash scripts/remote-run.sh './mvnw -B verify -Dtest=NoUnitTests -Dsurefire.failIfNoSpecifiedTests=false -Dit.test=MiIT'
#   bash scripts/remote-run.sh 'tail -100 target/failsafe-reports/com.codeja.master_acdc.MiIT-output.txt'
# Con un solo argumento, es una línea de shell; con varios, cada uno es una palabra del comando.
#
# El host sale de ACDC_REMOTE_VERIFY (por ejemplo "homelab"). verify-quality.sh lo usa para el Verify
# y el plugin de OpenCode obliga a usarlo para los tests con Testcontainers. Solo la persona edita
# este archivo.
#
# Cómo viaja el estado: un índice temporal (el índice real no se toca) añade todo el worktree y se
# convierte en un commit "foto" hijo de HEAD. Se empuja por SSH a un repo bare del host junto con
# origin/main, y allí un worktree por cada worktree local hace checkout de la foto y la deshace con
# reset --mixed: queda el mismo HEAD, los mismos cambios y los mismos archivos nuevos que aquí, que
# es lo que miran los gates (git diff origin/main, git ls-files -m -o). target/ no viaja ni se borra
# allí: los informes de la última ejecución se pueden leer con otro remote-run.
set -euo pipefail
# El host sale de ACDC_REMOTE_VERIFY o, si no existe, de ~/.acdc-remote-verify (una línea).
if [[ -z "${ACDC_REMOTE_VERIFY:-}" && -f "$HOME/.acdc-remote-verify" ]]; then
  ACDC_REMOTE_VERIFY=$(tr -d '\r\n[:space:]' < "$HOME/.acdc-remote-verify")
  export ACDC_REMOTE_VERIFY
fi

HOST=${ACDC_REMOTE_VERIFY:?"AC/DC: ACDC_REMOTE_VERIFY no está definido (host ssh del homelab)"}
BASE=${ACDC_REMOTE_DIR:-acdc}
(( $# > 0 )) || { echo "uso: scripts/remote-run.sh '<comando>'" >&2; exit 64; }
ROOT=$(git rev-parse --show-toplevel)
cd "$ROOT"
NAME=$(basename "$ROOT")
[[ "$NAME" =~ ^[A-Za-z0-9._-]+$ ]] || { echo "AC/DC: nombre de worktree no válido para el remoto: $NAME" >&2; exit 1; }

if (( $# == 1 )); then CMD=$1; else CMD=$(printf '%q ' "$@"); fi
CMD_B64=$(printf '%s' "$CMD" | base64 | tr -d '\n')

TMP_INDEX=$(mktemp)
trap 'rm -f "$TMP_INDEX"' EXIT
cp "$(git rev-parse --git-path index)" "$TMP_INDEX"
# safecrlf=false: los avisos de fin de línea de Windows no aportan nada a una foto temporal.
GIT_INDEX_FILE="$TMP_INDEX" git -c core.safecrlf=false add -A
TREE=$(GIT_INDEX_FILE="$TMP_INDEX" git write-tree)
SNAP=$(git commit-tree "$TREE" -p HEAD -m "acdc: foto del worktree $NAME para ejecución remota")

echo "▶ Remoto en $HOST ($NAME, foto ${SNAP:0:12}): $CMD" >&2
ssh -o BatchMode=yes "$HOST" "git init -q --bare $BASE/repo.git 2>/dev/null || true"
REFSPECS=("$SNAP:refs/acdc/$NAME")
git rev-parse -q --verify origin/main >/dev/null && REFSPECS+=("refs/remotes/origin/main:refs/remotes/origin/main")
git push -q --force "$HOST:$BASE/repo.git" "${REFSPECS[@]}"

# Un comando a la vez por worktree (Verify, IT a mano); entre worktrees los ordena el bloqueo de
# Testcontainers del host. bash -l: shell de login, con el PATH de la persona en el host.
ssh -o BatchMode=yes "$HOST" bash -l -s -- "$BASE" "$NAME" "$SNAP" "$CMD_B64" <<'REMOTE'
set -euo pipefail
BASE=$1; NAME=$2; SNAP=$3; CMD=$(printf '%s' "$4" | base64 -d)
cd "$HOME/$BASE"
exec 9>"$NAME.lock"
flock 9
if [[ ! -d "$NAME" ]]; then
  git -C repo.git worktree add -q --detach "../$NAME" "$SNAP"
fi
cd "$NAME"
git reset -q --hard
git clean -q -fd
git checkout -q --force --detach "$SNAP"
git reset -q --mixed HEAD~1
export ACDC_ON_REMOTE=1
eval "$CMD"
REMOTE

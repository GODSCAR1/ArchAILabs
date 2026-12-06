#!/usr/bin/env bash
# scripts/remote-verify.sh — Verify en el homelab: verify-quality.sh lo llama cuando existe
# ACDC_REMOTE_VERIFY. El transporte (foto del worktree, push por SSH, ejecución) está en remote-run.sh.
# Solo la persona edita este archivo.
set -euo pipefail
exec bash "$(dirname "$0")/remote-run.sh" bash ./verify-quality.sh "$@"

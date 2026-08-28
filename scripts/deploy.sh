#!/usr/bin/env bash
# One-command deployment.
#
#   ./scripts/deploy.sh build     build and tag both images
#   ./scripts/deploy.sh up        start the production stack
#   ./scripts/deploy.sh down      stop it, preserving the database volume
#   ./scripts/deploy.sh logs      follow logs
#   ./scripts/deploy.sh status    health of every service
#
# Refuses to start without the secrets it needs, rather than booting with
# defaults that would be unsafe in production.
set -euo pipefail
cd "$(dirname "$0")/.."

COMPOSE=(docker compose -f docker-compose.yml -f docker-compose.prod.yml)

require_env() {
  [ -f .env ] || { echo "ERROR: no .env. Start from .env.example." >&2; exit 1; }
  set -a; . ./.env; set +a

  local missing=()
  [ -n "${POSTGRES_PASSWORD:-}" ] || missing+=(POSTGRES_PASSWORD)
  [ -n "${JWT_SECRET:-}" ]        || missing+=(JWT_SECRET)
  if [ ${#missing[@]} -gt 0 ]; then
    echo "ERROR: missing required secrets: ${missing[*]}" >&2
    echo "Generate a signing key with: openssl rand -base64 48" >&2
    exit 1
  fi
  if [ "${#JWT_SECRET}" -lt 32 ]; then
    echo "ERROR: JWT_SECRET must be at least 32 bytes for HS256." >&2; exit 1
  fi
  case "${JWT_SECRET}" in
    *replace-me*|*local-development*|*smoke-test*)
      echo "ERROR: JWT_SECRET is still a placeholder. Generate a real one." >&2; exit 1 ;;
  esac
  if [ "${SPRING_PROFILES_ACTIVE:-}" = "demo" ]; then
    echo "WARNING: SPRING_PROFILES_ACTIVE=demo seeds demo accounts with known" >&2
    echo "         passwords. The prod overlay overrides it, but fix your .env." >&2
  fi
}

case "${1:-up}" in
  build)
    docker build -t "${BACKEND_IMAGE:-scheduler-backend:latest}" ./backend
    docker build -t "${FRONTEND_IMAGE:-scheduler-frontend:latest}" ./frontend
    echo "Images built." ;;
  up)
    require_env
    "${COMPOSE[@]}" up -d
    echo "Waiting for the API to report healthy..."
    for _ in $(seq 1 60); do
      if curl -sf "http://localhost:${BACKEND_PORT:-8080}/actuator/health" >/dev/null 2>&1; then
        echo "Up. Console: http://localhost:${FRONTEND_PORT:-3000}"; exit 0
      fi
      sleep 3
    done
    echo "API did not become healthy in time. Check: ./scripts/deploy.sh logs" >&2
    exit 1 ;;
  down)   "${COMPOSE[@]}" down ;;
  logs)   "${COMPOSE[@]}" logs -f --tail=100 ;;
  status) "${COMPOSE[@]}" ps ;;
  *) echo "Usage: $0 {build|up|down|logs|status}" >&2; exit 2 ;;
esac

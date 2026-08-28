#!/usr/bin/env bash
# Runs every automated test in the repository.
#
#   ./scripts/test.sh            all suites
#   ./scripts/test.sh backend    backend only
#   ./scripts/test.sh frontend   frontend only
#   ./scripts/test.sh unit       backend unit tests only (no Docker needed)
#
# The backend integration tests use Testcontainers, so Docker must be running.
set -euo pipefail

cd "$(dirname "$0")/.."
TARGET="${1:-all}"

have_java() { command -v mvn >/dev/null 2>&1; }

# Falls back to a Maven container when no local JDK/Maven is installed.
run_maven() {
  if have_java; then
    (cd backend && mvn "$@")
  else
    echo "No local Maven found; running in a container."
    docker run --rm \
      -v "$PWD/backend":/app \
      -v maven-repo:/root/.m2 \
      -v /var/run/docker.sock:/var/run/docker.sock \
      -e TESTCONTAINERS_HOST_OVERRIDE=host.docker.internal \
      -w /app maven:3.9-eclipse-temurin-21 mvn "$@"
  fi
}

backend_unit() {
  echo "--- backend unit tests (no database) ---"
  run_maven -B test \
    -Dtest='CronScheduleCalculatorTest,ExecutionStatusTest,JobPayloadValidatorTest' \
    -DfailIfNoSpecifiedTests=false
}

backend_all() {
  echo "--- backend: all tests (Testcontainers; Docker must be running) ---"
  run_maven -B verify
}

frontend_all() {
  echo "--- frontend: typecheck and tests ---"
  (cd frontend && npm ci --no-audit --no-fund && npx tsc --noEmit && npm test)
}

case "$TARGET" in
  unit)     backend_unit ;;
  backend)  backend_all ;;
  frontend) frontend_all ;;
  all)      backend_all; frontend_all ;;
  *) echo "Unknown target: $TARGET" >&2; exit 2 ;;
esac

echo "All requested suites passed."

#!/usr/bin/env bash
# Regenerates docs/Distributed-Job-Scheduler-Documentation.pdf from the markdown
# sources, so the PDF is never the only copy of anything.
set -euo pipefail
cd "$(dirname "$0")/.."

PDF_BIN="${MAKE_PDF_BIN:-$HOME/.claude/skills/gstack/make-pdf/dist/pdf}"
[ -x "$PDF_BIN" ] || { echo "make-pdf not found at $PDF_BIN" >&2; exit 1; }

TMP=$(mktemp -d)
trap 'rm -rf "$TMP"' EXIT

{
  echo "# Distributed Job Scheduler & Operations Console"; echo
  echo "Senior Software Developer Take-Home Assessment — Project 3"; echo
  echo "Java 21 · Spring Boot 3.5 · Next.js 16 · PostgreSQL 17 · LangChain4j"; echo
  echo "---"; echo
  echo "# Part I — Project Guide"; echo
  sed '1{/^# /d;}' README.md; echo
  echo "# Part II — Architecture & Design"; echo
  sed '1{/^# /d;}' docs/ARCHITECTURE.md; echo
  echo "# Part III — Deployment & Operations"; echo
  sed '1{/^# /d;}' docs/DEPLOYMENT.md
} > "$TMP/doc.md"

"$PDF_BIN" generate "$TMP/doc.md" \
  "$PWD/docs/Distributed-Job-Scheduler-Documentation.pdf" \
  --cover --toc --no-confidential

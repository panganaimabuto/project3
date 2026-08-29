#!/usr/bin/env bash
# Renders the documentation to PDF.
#
#   ./scripts/make-docs-pdf.sh              everything
#   ./scripts/make-docs-pdf.sh combined     only the single bound document
#   ./scripts/make-docs-pdf.sh separate     only the per-document PDFs
#
# Markdown stays the source of truth; every PDF here is generated, so none of
# them is the only copy of anything.
set -euo pipefail
cd "$(dirname "$0")/.."

PDF_BIN="${MAKE_PDF_BIN:-$HOME/.claude/skills/gstack/make-pdf/dist/pdf}"
[ -x "$PDF_BIN" ] || { echo "make-pdf not found at $PDF_BIN" >&2; exit 1; }

TARGET="${1:-all}"
OUT=docs/pdf
mkdir -p "$OUT"

TMP=$(mktemp -d)
trap 'rm -rf "$TMP"' EXIT

# make-pdf takes the document title from the first H1, so each source gets a
# cover that names it rather than inheriting whatever heading came first.
render() {                      # render <title> <output-name> <source>...
  local title="$1" name="$2"; shift 2
  { echo "# $title"; echo
    echo "Distributed Job Scheduler & Operations Console"; echo
    echo "Senior Software Developer Take-Home Assessment — Project 3"; echo
    echo "---"; echo
    for f in "$@"; do sed '1{/^# /d;}' "$f"; echo; done
  } > "$TMP/$name.md"
  "$PDF_BIN" generate "$TMP/$name.md" "$PWD/$OUT/$name.pdf" \
      --cover --toc --no-confidential --quiet
  printf '  %-42s %s\n' "$name.pdf" "$(du -h "$OUT/$name.pdf" | cut -f1)"
}

if [ "$TARGET" = "all" ] || [ "$TARGET" = "separate" ]; then
  echo "Per-document PDFs -> $OUT/"
  render "Getting Started"          "00-getting-started" docs/GETTING-STARTED.md
  render "Project Guide"            "01-project-guide"   README.md
  render "Architecture & Design"    "02-architecture"    docs/ARCHITECTURE.md
  render "Deployment & Operations"  "03-deployment"      docs/DEPLOYMENT.md
  render "Demo Recording Script"    "04-demo-script"     docs/DEMO-SCRIPT.md
  render "Architecture Decision Records" "05-decision-records" docs/adr/*.md
fi

if [ "$TARGET" = "all" ] || [ "$TARGET" = "combined" ]; then
  echo "Combined document ->"
  { echo "# Distributed Job Scheduler & Operations Console"; echo
    echo "Senior Software Developer Take-Home Assessment — Project 3"; echo
    echo "Java 21 · Spring Boot 3.5 · Next.js 16 · PostgreSQL 17 · LangChain4j"; echo
    echo "---"; echo
    echo "# Part I — Getting Started"; echo;          sed '1{/^# /d;}' docs/GETTING-STARTED.md; echo
    echo "# Part II — Project Guide"; echo;           sed '1{/^# /d;}' README.md; echo
    echo "# Part III — Architecture \& Design"; echo;   sed '1{/^# /d;}' docs/ARCHITECTURE.md; echo
    echo "# Part IV — Deployment \& Operations"; echo; sed '1{/^# /d;}' docs/DEPLOYMENT.md; echo
    echo "# Part V — Demo Recording Script"; echo;   sed '1{/^# /d;}' docs/DEMO-SCRIPT.md; echo
    echo "# Part VI — Decision Records"; echo
    for f in docs/adr/*.md; do sed '1{/^# /d;}' "$f"; echo; done
  } > "$TMP/combined.md"
  "$PDF_BIN" generate "$TMP/combined.md" \
      "$PWD/docs/Distributed-Job-Scheduler-Documentation.pdf" \
      --cover --toc --no-confidential --quiet
  printf '  %-42s %s\n' "Distributed-Job-Scheduler-Documentation.pdf" \
      "$(du -h docs/Distributed-Job-Scheduler-Documentation.pdf | cut -f1)"
fi

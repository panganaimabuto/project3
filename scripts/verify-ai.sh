#!/usr/bin/env bash
# Proves the AI schedule assistant end to end against whatever provider is
# configured. Shows the raw proposal, then the fire times the SERVER computed --
# the point being that the model's own claim about when it fires is discarded.
set -euo pipefail
cd "$(dirname "$0")/.."
set -a; . ./.env; set +a

API="${API:-http://localhost:8080}/api/v1"
REQUEST="${1:-run the daily reconciliation report every weekday at 6:30 PM}"

echo "provider: ${AI_PROVIDER:-mock}"
echo "request : \"$REQUEST\""
echo

TOKEN=$(curl -sf -X POST "$API/auth/login" \
  -H 'Content-Type: application/json' \
  -d "{\"username\":\"admin\",\"password\":\"${DEMO_ADMIN_PASSWORD:-admin123}\"}" \
  | python3 -c 'import sys,json;print(json.load(sys.stdin)["token"])')

RESP=$(curl -s -w '\n%{http_code}' -X POST "$API/ai/schedule-proposals" \
  -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' \
  -d "$(python3 -c 'import json,sys;print(json.dumps({"request":sys.argv[1]}))' "$REQUEST")")

CODE=$(tail -1 <<<"$RESP"); BODY=$(sed '$d' <<<"$RESP")
echo "HTTP $CODE"
python3 -m json.tool <<<"$BODY" 2>/dev/null || echo "$BODY"

if [ "$CODE" = "503" ]; then
  echo
  echo "The provider was unreachable. That is the designed failure mode: the"
  echo "console falls back to the manual cron field and nothing is persisted."
fi

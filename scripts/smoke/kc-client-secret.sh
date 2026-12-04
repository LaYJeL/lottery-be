#!/usr/bin/env bash
# Reads the lottery-backend client secret that Keycloak generated on the realm import (local stack only) and writes it
# to KEYCLOAK_CREDENTIALS_SECRET in the repository .env. Uses the master-realm bootstrap admin from .env.
# The secret is never printed.
#
#   scripts/smoke/kc-client-secret.sh            # Keycloak at http://localhost:8080
#   KC_URL=http://localhost:8080 scripts/smoke/kc-client-secret.sh
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
ENV_FILE="${ENV_FILE:-$ROOT/.env}"
KC_URL="${KC_URL:-http://localhost:8080}"
set -a
# shellcheck disable=SC1090
. "$ENV_FILE"
set +a
REALM="${KEYCLOAK_REALM:-lottery}"
CLIENT="${KEYCLOAK_RESOURCE:-lottery-backend}"

json() { python3 -c "import sys, json; d = json.load(sys.stdin); print($1)"; }

TOKEN="$(curl -sf -d grant_type=password -d client_id=admin-cli \
  --data-urlencode "username=${KC_BOOTSTRAP_ADMIN_USERNAME:?}" --data-urlencode "password=${KC_BOOTSTRAP_ADMIN_PASSWORD:?}" \
  "$KC_URL/realms/master/protocol/openid-connect/token" | json 'd["access_token"]')"
CLIENT_UUID="$(curl -sf -H "Authorization: Bearer $TOKEN" "$KC_URL/admin/realms/$REALM/clients?clientId=$CLIENT" | json 'd[0]["id"]')"
SECRET="$(curl -sf -H "Authorization: Bearer $TOKEN" "$KC_URL/admin/realms/$REALM/clients/$CLIENT_UUID/client-secret" | json 'd["value"]')"
[ -n "$SECRET" ] || { echo "no client secret returned for $CLIENT" >&2; exit 1; }

if grep -q '^KEYCLOAK_CREDENTIALS_SECRET=' "$ENV_FILE"; then
  python3 - "$ENV_FILE" "$SECRET" <<'PY'
import sys
path, secret = sys.argv[1], sys.argv[2]
lines = open(path).read().split('\n')
lines = [f'KEYCLOAK_CREDENTIALS_SECRET={secret}' if l.startswith('KEYCLOAK_CREDENTIALS_SECRET=') else l for l in lines]
open(path, 'w').write('\n'.join(lines))
PY
else
  printf '\nKEYCLOAK_CREDENTIALS_SECRET=%s\n' "$SECRET" >> "$ENV_FILE"
fi
echo "KEYCLOAK_CREDENTIALS_SECRET updated in $ENV_FILE (${#SECRET} characters)"

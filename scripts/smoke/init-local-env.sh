#!/usr/bin/env bash
# Creates the two git-ignored local files the smoke test needs, with freshly generated local-only values:
#   .env                                  from .env.example (DB / Keycloak / BitLabs test secrets, smoke users)
#   keycloak/import/lottery-users-0.json  local admin, second admin and a normal test user for the realm import
# Existing files are never overwritten. Nothing generated here is printed or committed.
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
cd "$ROOT"
gen() { openssl rand -hex "${1:-16}"; }

if [ -e .env ]; then
  echo ".env exists, left unchanged"
else
  DB_PW="$(gen)"
  sed -e "s/^KC_BOOTSTRAP_ADMIN_PASSWORD=.*/KC_BOOTSTRAP_ADMIN_PASSWORD=$(gen)/" \
      -e "s/^POSTGRES_PASSWORD=.*/POSTGRES_PASSWORD=$DB_PW/" \
      -e "s/^SPRING_DATASOURCE_PASSWORD=.*/SPRING_DATASOURCE_PASSWORD=$DB_PW/" \
      -e "s/^KC_DB_PASSWORD=.*/KC_DB_PASSWORD=$(gen)/" \
      -e "s/^BITLABS_ENABLED=.*/BITLABS_ENABLED=true/" \
      -e "s/^BITLABS_APP_TOKEN=.*/BITLABS_APP_TOKEN=local-smoke-app-token/" \
      -e "s/^BITLABS_APP_SECRET=.*/BITLABS_APP_SECRET=$(gen 20)/" \
      -e "s/^APP_CLICKS_IP_HASH_PEPPER=.*/APP_CLICKS_IP_HASH_PEPPER=$(gen 32)/" \
      .env.example > .env
  cat >> .env <<EOT

# --- Local smoke test (scripts/smoke) ---
# Hold-release job every 10 s for the smoke run (ShedLock keeps at least 30 s between runs)
APP_CONVERSIONS_RELEASE_CRON="*/10 * * * * *"
# Secret of the GENERIC test network the smoke test creates in the admin UI (secretRef "smokegen")
APP_NETWORKS_SECRETS_SMOKEGEN=$(gen 24)
# The realm stores the e-mail address as the username (registrationEmailAsUsername): sign in with the e-mail
SMOKE_ADMIN_USERNAME=admin@example.com
SMOKE_ADMIN_PASSWORD=$(gen 12)
SMOKE_ADMIN2_USERNAME=admin2@example.com
SMOKE_ADMIN2_PASSWORD=$(gen 12)
SMOKE_USER_USERNAME=smoke-user@example.com
SMOKE_USER_PASSWORD=$(gen 12)
EOT
  chmod 600 .env
  echo "created .env"
fi

USERS=keycloak/import/lottery-users-0.json
if [ -e "$USERS" ]; then
  echo "$USERS exists, left unchanged (it is only read on the first import of an empty Keycloak database)"
else
  set -a
  # shellcheck disable=SC1091
  . ./.env
  set +a
  python3 - "$USERS" <<'PY'
import json, os, sys
def user(email, first, last, password, admin):
    return {"username": email, "enabled": True, "emailVerified": True, "firstName": first, "lastName": last,
            "email": email, "requiredActions": [],
            "realmRoles": ["default-roles-lottery"] + (["ADMIN"] if admin else []),
            "credentials": [{"type": "password", "value": password, "temporary": False}]}
e = os.environ
doc = {"realm": "lottery", "users": [
    user(e["SMOKE_ADMIN_USERNAME"], "Admin", "User", e["SMOKE_ADMIN_PASSWORD"], True),
    user(e["SMOKE_ADMIN2_USERNAME"], "Second", "Admin", e["SMOKE_ADMIN2_PASSWORD"], True),
    user(e["SMOKE_USER_USERNAME"], "Smoke", "User", e["SMOKE_USER_PASSWORD"], False)]}
with open(sys.argv[1], "w") as f:
    json.dump(doc, f, indent=2)
PY
  # The Keycloak container runs as uid 1000 and must be able to read the mounted file
  chmod 644 "$USERS"
  echo "created $USERS"
fi
git check-ignore -q .env && git check-ignore -q "$USERS" && echo "both files are git-ignored"

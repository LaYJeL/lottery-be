#!/usr/bin/env bash
# Creates the two git-ignored local files the smoke test needs, with freshly generated local-only values:
#   .env                                  from .env.example (DB / Keycloak / BitLabs test secrets, smoke users)
#   keycloak/import/lottery-users-0.json  local admin, second admin and a normal test user for the realm import
# An existing .env keeps all its values: only the smoke-test keys it lacks are appended (e.g. a .env copied from
# .env.example by hand). An existing users file is never touched. Nothing generated here is printed or committed,
# and generated values never appear on a command line (ps): they only pass through shell builtins and pipes.
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
cd "$ROOT"
USERS=keycloak/import/lottery-users-0.json
SMOKE_KEYS=(APP_CONVERSIONS_RELEASE_CRON APP_NETWORKS_SECRETS_SMOKEGEN
  SMOKE_ADMIN_USERNAME SMOKE_ADMIN_PASSWORD SMOKE_ADMIN2_USERNAME SMOKE_ADMIN2_PASSWORD
  SMOKE_USER_USERNAME SMOKE_USER_PASSWORD)

for tool in openssl python3 git; do
  command -v "$tool" >/dev/null || { echo "ERROR: $tool is required (see scripts/smoke/README.md)" >&2; exit 1; }
done

gen() { openssl rand -hex "${1:-16}"; }

# Value of one smoke-test key, freshly generated where it is a secret
smoke_value() {
  case "$1" in
    # Hold-release job every 10 s for the smoke run (ShedLock keeps at least 30 s between runs)
    APP_CONVERSIONS_RELEASE_CRON) printf '"*/10 * * * * *"' ;;
    # Secret of the GENERIC test network the smoke test creates in the admin UI (secretRef "smokegen")
    APP_NETWORKS_SECRETS_SMOKEGEN) gen 24 ;;
    # The realm stores the e-mail address as the username (registrationEmailAsUsername): sign in with the e-mail
    SMOKE_ADMIN_USERNAME) printf 'admin@example.com' ;;
    SMOKE_ADMIN2_USERNAME) printf 'admin2@example.com' ;;
    SMOKE_USER_USERNAME) printf 'smoke-user@example.com' ;;
    *_PASSWORD) gen 12 ;;
  esac
}

has_key() { grep -q "^$1=" .env; }

if [ -e .env ]; then
  missing=()
  for key in "${SMOKE_KEYS[@]}"; do has_key "$key" || missing+=("$key"); done
  if [ "${#missing[@]}" -eq 0 ]; then
    echo ".env exists and has all smoke-test keys, left unchanged"
  else
    {
      printf '\n# --- Local smoke test (scripts/smoke), appended by init-local-env.sh ---\n'
      for key in "${missing[@]}"; do printf '%s=%s\n' "$key" "$(smoke_value "$key")"; done
    } >> .env
    chmod 600 .env
    echo ".env exists: appended the missing smoke-test keys ${missing[*]} (and set its mode to 600)"
    if [ -e "$USERS" ] && printf '%s\n' "${missing[@]}" | grep -q '_PASSWORD$'; then
      echo "WARNING: $USERS already exists, so the smoke passwords just added to .env do not match it." >&2
      echo "         Delete $USERS, run this script again and re-import Keycloak (docker compose down -v)." >&2
    fi
  fi
else
  DB_PW="$(gen)"
  # Line by line in the shell, so that no generated value appears in a process argument list
  while IFS= read -r line || [ -n "$line" ]; do
    case "$line" in
      KC_BOOTSTRAP_ADMIN_PASSWORD=*) line="KC_BOOTSTRAP_ADMIN_PASSWORD=$(gen)" ;;
      POSTGRES_PASSWORD=*) line="POSTGRES_PASSWORD=$DB_PW" ;;
      SPRING_DATASOURCE_PASSWORD=*) line="SPRING_DATASOURCE_PASSWORD=$DB_PW" ;;
      KC_DB_PASSWORD=*) line="KC_DB_PASSWORD=$(gen)" ;;
      BITLABS_ENABLED=*) line="BITLABS_ENABLED=true" ;;
      BITLABS_APP_TOKEN=*) line="BITLABS_APP_TOKEN=local-smoke-app-token" ;;
      BITLABS_APP_SECRET=*) line="BITLABS_APP_SECRET=$(gen 20)" ;;
      APP_CLICKS_IP_HASH_PEPPER=*) line="APP_CLICKS_IP_HASH_PEPPER=$(gen 32)" ;;
    esac
    printf '%s\n' "$line"
  done < .env.example > .env
  {
    printf '\n# --- Local smoke test (scripts/smoke) ---\n'
    for key in "${SMOKE_KEYS[@]}"; do printf '%s=%s\n' "$key" "$(smoke_value "$key")"; done
  } >> .env
  chmod 600 .env
  echo "created .env"
fi

set -a
# shellcheck disable=SC1091
. ./.env
set +a

# Values the scenario needs that this script does not change in an existing .env
[ "${BITLABS_ENABLED:-}" = "true" ] || echo "WARNING: BITLABS_ENABLED is not true in .env; the BitLabs checks will fail." >&2
[ -n "${BITLABS_APP_SECRET:-}" ] || echo "WARNING: BITLABS_APP_SECRET is empty in .env; the BitLabs checks will fail." >&2
for key in KC_BOOTSTRAP_ADMIN_PASSWORD POSTGRES_PASSWORD KC_DB_PASSWORD; do
  case "${!key:-}" in your_*_here|"") echo "WARNING: $key in .env is still the .env.example placeholder." >&2 ;; esac
done

if [ -e "$USERS" ]; then
  echo "$USERS exists, left unchanged (it is only read on the first import of an empty Keycloak database)"
else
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

# Both files hold local secrets: refuse to finish quietly when git would pick them up
not_ignored=()
for file in .env "$USERS"; do git check-ignore -q "$file" || not_ignored+=("$file"); done
if [ "${#not_ignored[@]}" -ne 0 ]; then
  echo "ERROR: not git-ignored (or not inside a git checkout): ${not_ignored[*]}" >&2
  echo "       They contain generated secrets. Add them to .gitignore and never commit them." >&2
  exit 1
fi
echo "both files are git-ignored"

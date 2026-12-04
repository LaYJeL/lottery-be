#!/usr/bin/env bash
# Runs the backend jar on the host against the docker-compose infrastructure (db on 5434, Keycloak on 8080).
# Reads the git-ignored .env of the repository and replaces the docker-internal host names with localhost.
# Swagger stays at its default (off) unless SWAGGER_ENABLED is set in the calling shell.
#
#   scripts/smoke/run-backend.sh            # (re)builds the jar from the current sources, then runs it in the foreground
#   JAR=/path/to/app.jar scripts/smoke/run-backend.sh   # runs exactly that jar, no build
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
ENV_FILE="${ENV_FILE:-$ROOT/.env}"
[ -f "$ENV_FILE" ] || { echo "missing $ENV_FILE (run scripts/smoke/init-local-env.sh, see scripts/smoke/README.md)" >&2; exit 1; }

SWAGGER_FROM_CALLER="${SWAGGER_ENABLED-}"
set -a
# shellcheck disable=SC1090
. "$ENV_FILE"
set +a
# Swagger: default off for the smoke run (the .env.example value is meant for the compose backend service)
if [ -n "$SWAGGER_FROM_CALLER" ]; then export SWAGGER_ENABLED="$SWAGGER_FROM_CALLER"; else unset SWAGGER_ENABLED; fi

export SPRING_PROFILES_ACTIVE="${SPRING_PROFILES_ACTIVE:-local}"
export SPRING_DATASOURCE_URL="jdbc:postgresql://localhost:5434/${POSTGRES_DB:-lottery_db}"
export SPRING_DATASOURCE_USERNAME="${POSTGRES_USER:-lottery_user}"
export SPRING_DATASOURCE_PASSWORD="${POSTGRES_PASSWORD:?POSTGRES_PASSWORD missing in .env}"
export SPRING_SECURITY_OAUTH2_RESOURCESERVER_JWT_ISSUER_URI="http://localhost:8080/realms/${KEYCLOAK_REALM:-lottery}"
export SPRING_SECURITY_OAUTH2_RESOURCESERVER_JWT_JWK_SET_URI="http://localhost:8080/realms/${KEYCLOAK_REALM:-lottery}/protocol/openid-connect/certs"
export KEYCLOAK_AUTH_SERVER_URL="http://localhost:8080"

JAR="${JAR:-}"
if [ -z "$JAR" ]; then
  # Always build: bootJar is incremental (seconds when nothing changed), and a jar left over from an older checkout
  # would otherwise be started silently and test old code
  (cd "$ROOT" && ./gradlew bootJar --no-daemon -q)
  JAR="$(ls -t "$ROOT"/build/libs/*-SNAPSHOT.jar | grep -v plain | head -1)"
fi
echo "backend: $JAR (profile $SPRING_PROFILES_ACTIVE, public base URL ${APP_PUBLIC_API_BASE_URL:-unset})" >&2
exec java -jar "$JAR"

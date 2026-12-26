#!/bin/sh
set -eu
cd "$(dirname "$0")"
if [ "${1:-}" != "--use-jar" ]; then
  sh mvnw -B -ntp -DskipTests package
fi
test -f target/ragdiff.jar
if [ ! -e .env.release ]; then
  umask 077
  set -C
  for key in MYSQL_ROOT_PASSWORD RAGDIFF_DB_PASSWORD RAGDIFF_REDIS_PASSWORD RAGDIFF_ADMIN_PASSWORD RAGDIFF_JWT_SECRET; do
    value=$(openssl rand -base64 32)
    printf '%s=%s\n' "$key" "$value"
  done >.env.release
fi
docker compose --env-file .env.release -f compose.release.yaml up -d --build --wait --wait-timeout 240
echo 'RagDiff team ready. Default URL http://127.0.0.1:18090/account.html'
echo 'Initial admin password is RAGDIFF_ADMIN_PASSWORD in .env.release. Change it after login.'

#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
tmp=$(mktemp -d)
export COMPOSE_PROJECT_NAME="ah-stage-$$" AH_ENV="$tmp/.env" RELEASE="ah-stage-$$"
bash init.sh
dc() { docker compose --env-file "$AH_ENV" "$@"; }
trap 'dc down -v; rm -rf "$tmp"' EXIT
if bash deploy.sh public; then exit 1; fi
bash deploy.sh internal
SKIP_BUILD=1 bash deploy.sh internal
test "$(dc exec -T db psql -At -U autohealth -c "select count(*) from users")" = 1
dc exec -T api python -c "import os; assert os.getuid() != 0 and 'ADMIN_PASSWORD' not in os.environ"

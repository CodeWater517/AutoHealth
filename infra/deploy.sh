#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"
env_file=${AH_ENV:-.env}
[[ -f "$env_file" ]] || { echo "Run init.sh first" >&2; exit 2; }
dc() { docker compose --env-file "$env_file" "$@"; }
setting() { sed -n "s/^$1=//p" "$env_file"; }
mode=${1:-internal}
case "$mode" in
    internal) ;;
    public)
        export DOMAIN=${DOMAIN:-$(setting DOMAIN)}
        [[ "$DOMAIN" =~ ^([a-zA-Z0-9][a-zA-Z0-9-]*\.)+[a-zA-Z]{2,}$ ]] || {
            echo "Set DOMAIN to a DNS name without scheme or port" >&2; exit 2; }
        dc --profile public run --rm --no-deps -T caddy caddy validate --config /etc/caddy/Caddyfile
        ;;
    *) echo "Usage: deploy.sh internal|public" >&2; exit 2 ;;
esac
worker=${ENABLE_WORKER:-$(setting ENABLE_WORKER)}
if [[ "$worker" == true && "${INSTALL_AI:-$(setting INSTALL_AI)}" != true ]]; then
    echo "Worker requires INSTALL_AI=true" >&2; exit 2
fi
dc config -q
if [[ "$mode" == internal ]]; then dc --profile public stop caddy; fi
if [[ "${SKIP_BUILD:-0}" != 1 ]]; then dc build api; fi
dc up -d --wait --wait-timeout 120 db
dc --profile worker stop worker api
dc run --rm --no-deps -T api alembic upgrade head
(
    ADMIN_USERNAME=$(setting ADMIN_USERNAME)
    ADMIN_PASSWORD=$(setting ADMIN_PASSWORD)
    export ADMIN_USERNAME ADMIN_PASSWORD
    dc run --rm --no-deps -T -e ADMIN_USERNAME -e ADMIN_PASSWORD api python -m app.bootstrap
)
dc up -d --no-build --wait --wait-timeout 120 api
if [[ "$worker" == true ]]; then
    dc --profile worker up -d --no-build --wait --wait-timeout 120 worker
fi
if [[ "$mode" == public ]]; then
    dc --profile public up -d --no-build --wait --wait-timeout 120 --force-recreate --no-deps caddy
    curl --fail --silent --show-error --retry 12 --retry-all-errors --retry-delay 5 \
        --max-time 10 "https://$DOMAIN/healthz" >/dev/null
fi
dc --profile public --profile worker ps

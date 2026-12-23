#!/usr/bin/env bash
# Operate the isolated IP gateway without recreating the API or database.
set -euo pipefail
cd "$(dirname "$0")"
dc() { docker compose --env-file .env.ip -f compose.ip.yaml "$@"; }
case ${1:-check} in
  stop) dc down; exit 0 ;;
  start|check|validate) ;;
  *) echo 'Usage: bash ip-https.sh [validate|start|check|stop]' >&2; exit 2 ;;
esac
# Use exactly the value passed to the container, including shell overrides.
ip=$(dc config --format json | python3 -c '
import ipaddress,json,sys
ip=ipaddress.IPv4Address(json.load(sys.stdin)["services"]["gateway"]["environment"]["PUBLIC_IP"])
if not ip.is_global or ip.is_multicast:
    sys.exit("A public unicast IPv4 address is required")
print(ip)')
if [[ ${1:-check} == validate || ${1:-check} == start ]]; then
  dc run --rm --no-deps -T gateway caddy validate --config /etc/caddy/Caddyfile
  [[ $1 == start ]] || exit 0
  dc up -d --no-deps --wait --wait-timeout 60 gateway
fi
# Connect locally with full public certificate and IP identity verification.
probe() {
  curl --noproxy '*' --silent --show-error --max-time 8 --connect-to "$ip:443:127.0.0.1:443" \
    --output /dev/null --write-out '%{http_code}' "https://$ip/$1"
}
[[ $(probe healthz) == 200 && $(probe api/v1/export) == 401 && $(probe docs) == 404 ]] || {
  echo "HTTPS not ready. Check the gateway logs, TCP 443 and certificate issuance." >&2
  exit 1
}
echo "Local TLS and route checks passed. Verify https://$ip/healthz from another network."

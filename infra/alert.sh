#!/usr/bin/env bash
set -euo pipefail
echo "AutoHealth backup failed. Inspect autohealth-backup.service in journald." >&2
if [[ -f /etc/autohealth/alert.curl ]]; then
    exec curl --disable --config /etc/autohealth/alert.curl --proto '=https' \
        --fail --silent --show-error --retry 3 --max-time 20 --output /dev/null
fi

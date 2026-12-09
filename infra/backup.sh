#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"
umask 077
: "${AGE_RECIPIENT:?set age public key}"
[[ -z "${REMOTE:-}" || "$REMOTE" =~ ^[a-zA-Z0-9_-]+:.+ ]] || { echo "Invalid rclone path" >&2; exit 2; }
dir=${BACKUP_DIR:-/var/backups/autohealth}
mkdir -p "$dir"
file="autohealth-$(date -u +%Y%m%dT%H%M%SZ)-$(openssl rand -hex 4).dump.age"
part=$(mktemp "$dir/.incomplete.XXXXXXXX")
trap 'rm -f "$part"' EXIT
docker compose --env-file "${AH_ENV:-.env}" exec -T db \
    pg_dump -Fc --no-comments --no-owner --no-privileges -U autohealth -d autohealth \
    | age -r "$AGE_RECIPIENT" > "$part"
mv "$part" "$dir/$file"
if [[ -n "${REMOTE:-}" ]]; then
    rclone copyto --immutable "$dir/$file" "${REMOTE%/}/$file"
    rclone cat "${REMOTE%/}/$file" | cmp -s "$dir/$file" -
    echo "Verified encrypted offsite copy: $file"
else
    echo "Local encrypted backup only. Offsite protection is disabled: $file" >&2
fi
find "$dir" -type f -name 'autohealth-*.dump.age' -mtime +6 -delete

#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"
umask 077
set -C
db=$(openssl rand -hex 32)
admin=$(openssl rand -hex 20)
pg=$(openssl rand -hex 32)
cat > "${AH_ENV:-.env}" <<CONFIG
DB_PASSWORD=$db
POSTGRES_PASSWORD=$pg
ADMIN_USERNAME=owner
ADMIN_PASSWORD=$admin
DOMAIN=
INSTALL_AI=false
AI_PHOTO_ENABLED=false
AI_PHOTO_MODEL=
ENABLE_WORKER=false
RELEASE=v0.1.2
CONFIG
echo "Created protected configuration. Keep an offline copy."

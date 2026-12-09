#!/usr/bin/env bash
# Creates a disposable stack, uses local loopback storage, sends no notifications.
set -euo pipefail
cd "$(dirname "$0")/.."
tmp=$(mktemp -d)
export COMPOSE_PROJECT_NAME="ah-drill-$$" AH_ENV="$tmp/.env"
export BACKUP_DIR="$tmp/archive" REMOTE="teststore:$tmp/remote" RCLONE_CONFIG="$tmp/rclone.conf"
printf '[teststore]\ntype = local\n' > "$RCLONE_CONFIG"
bash init.sh
dc() { docker compose --env-file "$AH_ENV" "$@"; }
trap 'dc down -v; rm -rf "$tmp"' EXIT
dc up -d --wait db
dc exec -T db psql -v ON_ERROR_STOP=1 -U autohealth <<'SQL'
CREATE TABLE logs(id serial primary key, detail text, vec vector(3));
INSERT INTO logs(detail,vec) VALUES ('样例', '[1,2,3]'), (E'line\nbreak', NULL);
SQL
age-keygen -o "$tmp/key" 2>/dev/null
export AGE_RECIPIENT=$(age-keygen -y "$tmp/key")
REMOTE= BACKUP_DIR="$tmp/local" bash backup.sh
test -s "$tmp"/local/*.age
bash backup.sh
cmp "$tmp"/archive/*.age "$tmp"/remote/*.age
dc exec -T db psql -v ON_ERROR_STOP=1 -U autohealth -c "DELETE FROM logs"
bash verify-restore.sh "$tmp"/remote/*.age "$tmp/key"
test "$(dc exec -T db psql -At -U autohealth -c "select count(*) from logs")" = 0
head -c 256 "$tmp"/remote/*.age > "$tmp/broken.age"
if bash verify-restore.sh "$tmp/broken.age" "$tmp/key"; then exit 1; fi

#!/usr/bin/env bash
# Only ever target a fresh, isolated PostgreSQL container. Never touch a live DB.
set -euo pipefail
cd "$(dirname "$0")"
archive=${1:?absolute path to dump.age}
identity=${2:?absolute path to age identity}
decrypt() { age -d -i "$identity" "$archive"; }
id=$(docker run -d --network none --memory 640m --cpus 1 \
    --tmpfs /var/lib/postgresql/data:size="${DRILL_SIZE:-384m}" \
    -e POSTGRES_HOST_AUTH_METHOD=trust "${PG_IMAGE:-pgvector/pgvector:pg17}")
trap 'docker rm -fv "$id" >/dev/null' EXIT
db() { docker exec -i "$id" "$@"; }
for ((n=0; n<60; n++)); do
    if docker exec "$id" pg_isready -q -h 127.0.0.1 -U postgres; then break; fi
    sleep 1
done
db psql -v ON_ERROR_STOP=1 -U postgres <<'SQL'
CREATE USER autohealth;
CREATE DATABASE autohealth;
SQL
db psql -v ON_ERROR_STOP=1 -U postgres -d autohealth <<'SQL'
GRANT CREATE ON SCHEMA public TO autohealth;
CREATE EXTENSION vector;
SQL
expected=$(decrypt | db pg_restore --data-only -f - | python3 data-digest.py)
decrypt | db pg_restore --exit-on-error --single-transaction --no-owner --no-privileges -U autohealth -d autohealth
actual=$(db pg_dump --data-only --no-comments --no-privileges -U autohealth -d autohealth | python3 data-digest.py)
[[ "$actual" == "$expected" ]] || { echo "Restored data mismatch" >&2; exit 1; }
echo "Isolated restore verified. All table data and sequence positions match."

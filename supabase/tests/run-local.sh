#!/usr/bin/env bash
# 在本機開一個暫時的 PostgreSQL，套 migration，跑權限測試，跑完整個刪掉。不連任何正式資料庫。
# 需要：PostgreSQL 15 以上的 initdb、pg_ctl、psql（PG_BIN 可指定資料夾）。
set -euo pipefail
here="$(cd "$(dirname "$0")" && pwd)"
PG_BIN="${PG_BIN:-$(dirname "$(command -v initdb 2>/dev/null || ls /usr/lib/postgresql/*/bin/initdb | tail -1)")}"
tmp="$(mktemp -d)"
port="${PGPORT_TEST:-55432}"
cleanup() { "$PG_BIN/pg_ctl" -D "$tmp/data" -m immediate stop >/dev/null 2>&1 || true; rm -rf "$tmp"; }
trap cleanup EXIT
"$PG_BIN/initdb" -D "$tmp/data" -U postgres -A trust >/dev/null
"$PG_BIN/pg_ctl" -D "$tmp/data" -o "-p $port -k $tmp -c listen_addresses=''" -l "$tmp/log" start >/dev/null
psql_() { "$PG_BIN/psql" -h "$tmp" -p "$port" -U postgres -d postgres -v ON_ERROR_STOP=1 -q "$@"; }
psql_ -f "$here/local-stub.sql"
for f in "$here"/../migrations/*.sql; do psql_ -f "$f"; done
psql_ -f "$here/permissions.sql"
PSQL="$PG_BIN/psql -h $tmp -p $port -U postgres -d postgres -v ON_ERROR_STOP=1" bash "$here/concurrency.sh"

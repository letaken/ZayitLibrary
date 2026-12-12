#!/usr/bin/env bash
# seforim.db in the browser: packs the books with packer/db_packs.py, assembles them in Chromium with sql.js and
# web/assemble-db.mjs, and compares the result, table by table, with the database zayit-subset's Builder statements
# make from the full library (test/reference_db.py).
#   run-db.sh LIBRARY_DIR BOOK_ID...     (LIBRARY_DIR: an unpacked Zayit library, with seforim.db)
set -eo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
LIB="$1"; shift
W="$ROOT/build/db"
mkdir -p "$W"
if [ ! -f "$W/npm/node_modules/sql.js/dist/sql-wasm.wasm" ]; then
  (mkdir -p "$W/npm" && cd "$W/npm" && npm init -y >/dev/null && npm i -s sql.js@1.17.0)
fi
rm -rf "$W/packs"
python3 -I "$ROOT/packer/db_packs.py" "$LIB/seforim.db" "$W/packs" "$@" | tail -1
python3 -I "$ROOT/test/reference_db.py" "$LIB/seforim.db" "$W/reference.db" "$@"
node "$ROOT/test/browser-db.cjs" "$W/npm/node_modules/sql.js/dist" "$W/packs" "$W/assembled.db" "$@" | grep -v "page: book"
python3 -I "$ROOT/test/compare_db.py" "$W/assembled.db" "$W/reference.db"

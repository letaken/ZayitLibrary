#!/usr/bin/env bash
# The full-text index on a stand-in library: 12 books, one segment each; segments.mjs keeps books 3, 5 and 7, in Node
# and in Chromium; the result must pass CheckIndex and search like an index built from those books alone.
set -eo pipefail
source "$(dirname "$0")/lib.sh"
rm -rf "$BUILD/idx"
java_run MakeIndex "$BUILD/idx/all" "$BUILD/idx/control" 3 5 7
node "$ROOT/test/subset-cli.mjs" "$BUILD/idx/all" "$BUILD/idx/subset" _2 _4 _6
java_run Verify "$BUILD/idx/subset" "$BUILD/idx/control"
node "$ROOT/test/browser-test.cjs"
java_run Verify "$BUILD/idx/subset" "$BUILD/idx/control" | grep -E "CheckIndex|RESULT"

#!/usr/bin/env bash
# Zayit's two search indexes, split by book (and by author for the suggestions): packer/SplitIndex.java on an unpacked
# library, then for a set of books segments.mjs assembles the index, and VerifyText compares it with the one
# zayit-subset's Builder makes (the same documents merged into one segment).
#   run-text-split.sh LIBRARY_DIR BOOK_ID...       (the split of the full-text index takes about 15 minutes on 4 cores)
set -eo pipefail
source "$(dirname "$0")/lib.sh"
LIB="$1"; shift
W="$BUILD/index"
mkdir -p "$W"
for kind in text lookup; do
  src="$LIB/seforim.db.lucene"; [ $kind = lookup ] && src="$LIB/seforim.db.lookup.lucene"
  [ -f "$W/$kind-split.groups.tsv" ] || java_run SplitIndex $kind "$src" "$W/$kind-split"
done
G=$(printf "book:%s," "$@"); G=${G%,}
AUTHORS=$(python3 -I -c "
import sqlite3,sys;c=sqlite3.connect('file:$LIB/seforim.db?mode=ro',uri=True)
print(','.join('author:%d'%r[0] for r in c.execute('select distinct authorId from book_author where bookId in (%s)'%','.join(sys.argv[1:]))))" "$@")
for kind in text lookup; do
  groups="$G"; [ $kind = lookup ] && [ -n "$AUTHORS" ] && groups="$G,$AUTHORS"
  src="$LIB/seforim.db.lucene"; [ $kind = lookup ] && src="$LIB/seforim.db.lookup.lucene"
  segs=$(awk -F'\t' -v G=",$groups," 'index(G, ","$2",")>0 {print $1}' "$W/$kind-split.groups.tsv")
  node "$ROOT/test/subset-cli.mjs" "$W/$kind-split" "$W/$kind-subset" $segs | tail -1
  java_run VerifyText "$src" "$W/$kind-subset" "$W/$kind-control" "$groups"
done

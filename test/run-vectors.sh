#!/usr/bin/env bash
# Pardes' vector index (pardes.vec.lucene, about 1.8 GB to download): splits 62 books (60 at random and the two largest)
# into a segment each, then assembles 21 of them and all 62 with segments.mjs, and compares semantic search with the
# original's. Usage: run-vectors.sh [semantic release tag]
set -eo pipefail
source "$(dirname "$0")/lib.sh"
TAG="${1:-semantic-8-v3-20261012193827}"
V="$BUILD/vectors"
mkdir -p "$V"
if [ ! -d "$V/pardes.vec.lucene" ]; then
  curl -sSL --retry 4 -C - -o "$V/pardes.vec.lucene.zip" "https://github.com/efrul/Pardes/releases/download/$TAG/pardes.vec.lucene.zip"
  (cd "$V" && unzip -q pardes.vec.lucene.zip && rm pardes.vec.lucene.zip)
fi
rm -rf "$V/split" "$V/subset-21" "$V/subset-62"
java_run SplitByBook "$V/pardes.vec.lucene" "$V/split" -1   # writes vec-books-all.tsv only
BOOKS=$( (shuf -n 60 --random-source=<(yes) "$V/vec-books-all.tsv" | cut -f1; echo 5876; echo 6174) | sort -n | uniq | paste -sd,)
java_run SplitByBook "$V/pardes.vec.lucene" "$V/split" "$BOOKS"
PICK=$(awk 'NR%3==1' "$V/split.books.tsv")
node "$ROOT/test/subset-cli.mjs" "$V/split" "$V/subset-21" $(echo "$PICK" | cut -f1)
java_run VerifyVectors "$V/pardes.vec.lucene" "$V/subset-21" "$(echo "$PICK" | cut -f2 | paste -sd,)"
node "$ROOT/test/subset-cli.mjs" "$V/split" "$V/subset-62" $(cut -f1 "$V/split.books.tsv")
java_run VerifyVectors "$V/pardes.vec.lucene" "$V/subset-62" "$(cut -f2 "$V/split.books.tsv" | paste -sd,)"
du -sh "$V/subset-62" "$V/pardes.vec.lucene"

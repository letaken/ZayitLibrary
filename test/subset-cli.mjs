// node subset-cli.mjs SRC_INDEX OUT_INDEX SEGMENT... : what the page will do, on files instead of downloads.
import fs from "node:fs";
import path from "node:path";
import { parse, write, subset, fileName, belongsTo } from "../web/segments.mjs";

const [src, out, ...keep] = process.argv.slice(2);
const commit = fs.readdirSync(src).filter((f) => /^segments_[0-9a-z]+$/.test(f)).sort().at(-1);
const info = parse(new Uint8Array(fs.readFileSync(path.join(src, commit))));
console.log(`${commit}: ${info.segments.length} segments, Lucene ${info.luceneVersion.join(".")}, user data ${JSON.stringify(info.userData)}`);

// Rewriting every segment must give back the same bytes apart from the commit id and version and the checksum
const again = parse(write(info));
console.log("round trip:", JSON.stringify(again, (k, v) => (typeof v === "bigint" ? v.toString() : v)) === JSON.stringify({ ...info, version: info.version + 1n }, (k, v) => (typeof v === "bigint" ? v.toString() : v)) ? "same" : "DIFFERENT");

const small = subset(info, keep);
fs.rmSync(out, { recursive: true, force: true });
fs.mkdirSync(out, { recursive: true });
let n = 0;
for (const f of fs.readdirSync(src)) if (keep.some((s) => belongsTo(f, s))) { fs.copyFileSync(path.join(src, f), path.join(out, f)); n++; }
fs.writeFileSync(path.join(out, fileName(small)), write(small));
console.log(`wrote ${fileName(small)} with ${small.segments.length} segments and copied ${n} segment files`);

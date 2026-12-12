// Reads and writes Lucene's commit file (segments_N, format VERSION_86 of Lucene 9.x/10.x) with plain bytes:
// no Node API, so the same code runs in a browser. The packer publishes the full index, one segment per book; this
// keeps the segments of the chosen books and writes a commit that lists only them. Segment files are not touched.

const CODEC_MAGIC = 0x3fd76c17;
const FOOTER_MAGIC = ~CODEC_MAGIC | 0;
const enc = new TextEncoder(), dec = new TextDecoder();

class Reader {
  constructor(b) { this.b = b; this.p = 0; this.v = new DataView(b.buffer, b.byteOffset, b.byteLength); }
  byte() { return this.b[this.p++]; }
  bytes(n) { const x = this.b.subarray(this.p, this.p + n); this.p += n; return x; }
  beInt() { const x = this.v.getInt32(this.p, false); this.p += 4; return x; }
  beLong() { const x = this.v.getBigInt64(this.p, false); this.p += 8; return x; }
  vlong() { let r = 0n, s = 0n, c; do { c = this.byte(); r |= BigInt(c & 0x7f) << s; s += 7n; } while (c & 0x80); return r; }
  vint() { return Number(this.vlong()); }
  string() { return dec.decode(this.bytes(this.vint())); }
  set() { const n = this.vint(), a = []; for (let i = 0; i < n; i++) a.push(this.string()); return a; }
  map() { const n = this.vint(), m = []; for (let i = 0; i < n; i++) m.push([this.string(), this.string()]); return m; }
}

class Writer {
  constructor() { this.a = []; }
  byte(x) { this.a.push(x & 0xff); }
  bytes(x) { for (const c of x) this.a.push(c); }
  beInt(x) { for (let s = 24; s >= 0; s -= 8) this.byte(x >>> s); }
  beLong(x) { x = BigInt.asUintN(64, x); for (let s = 56n; s >= 0n; s -= 8n) this.byte(Number((x >> s) & 0xffn)); }
  vlong(x) { x = BigInt(x); while (x >= 0x80n) { this.byte(Number(x & 0x7fn) | 0x80); x >>= 7n; } this.byte(Number(x)); }
  vint(x) { this.vlong(x); }
  string(s) { const u = enc.encode(s); this.vint(u.length); this.bytes(u); }
  set(a) { this.vint(a.length); for (const s of a) this.string(s); }
  map(m) { this.vint(m.length); for (const [k, v] of m) { this.string(k); this.string(v); } }
  out() { return Uint8Array.from(this.a); }
}

const CRC_TABLE = (() => {
  const t = new Uint32Array(256);
  for (let n = 0; n < 256; n++) { let c = n; for (let k = 0; k < 8; k++) c = c & 1 ? 0xedb88320 ^ (c >>> 1) : c >>> 1; t[n] = c >>> 0; }
  return t;
})();
export function crc32(b) { let c = 0xffffffff; for (const x of b) c = CRC_TABLE[(c ^ x) & 0xff] ^ (c >>> 8); return (c ^ 0xffffffff) >>> 0; }

export function parse(bytes) {
  const r = new Reader(bytes);
  if (r.beInt() !== CODEC_MAGIC) throw new Error("not a Lucene commit file");
  const codec = r.string(), format = r.beInt();
  if (codec !== "segments" || format !== 10) throw new Error(`unsupported commit format ${codec}/${format}`);
  const id = r.bytes(16), suffix = dec.decode(r.bytes(r.byte()));
  const info = { format, suffix, luceneVersion: [r.vint(), r.vint(), r.vint()], createdMajor: r.vint(), version: r.beLong(), counter: r.vlong() };
  const size = r.beInt();
  info.minSegmentVersion = size > 0 ? [r.vint(), r.vint(), r.vint()] : null;
  info.segments = [];
  for (let i = 0; i < size; i++) {
    const s = { name: r.string(), id: r.bytes(16), codec: r.string(), delGen: r.beLong(), delCount: r.beInt(), fieldInfosGen: r.beLong(), docValuesGen: r.beLong(), softDelCount: r.beInt() };
    s.sciId = r.byte() === 1 ? r.bytes(16) : null;
    s.fieldInfosFiles = r.set();
    const n = r.beInt();
    s.dvUpdatesFiles = [];
    for (let k = 0; k < n; k++) s.dvUpdatesFiles.push([r.beInt(), r.set()]);
    info.segments.push(s);
  }
  info.userData = r.map();
  const end = r.p;
  if (r.beInt() !== FOOTER_MAGIC || r.beInt() !== 0) throw new Error("bad footer");
  const crc = r.beLong();
  if (BigInt(crc32(bytes.subarray(0, end + 8))) !== crc) throw new Error("checksum mismatch");
  if (r.p !== bytes.length) throw new Error("trailing bytes");
  return info;
}

export function write(info, randomId = () => crypto.getRandomValues(new Uint8Array(16))) {
  const w = new Writer();
  w.beInt(CODEC_MAGIC); w.string("segments"); w.beInt(info.format);
  w.bytes(randomId());
  const suf = enc.encode(info.suffix); w.byte(suf.length); w.bytes(suf);
  for (const x of info.luceneVersion) w.vint(x);
  w.vint(info.createdMajor);
  w.beLong(info.version + 1n); // a new commit of the same index
  w.vlong(info.counter);
  w.beInt(info.segments.length);
  if (info.segments.length > 0) for (const x of info.minSegmentVersion) w.vint(x);
  for (const s of info.segments) {
    w.string(s.name); w.bytes(s.id); w.string(s.codec);
    w.beLong(s.delGen); w.beInt(s.delCount); w.beLong(s.fieldInfosGen); w.beLong(s.docValuesGen); w.beInt(s.softDelCount);
    if (s.sciId) { w.byte(1); w.bytes(s.sciId); } else w.byte(0);
    w.set(s.fieldInfosFiles);
    w.beInt(s.dvUpdatesFiles.length);
    for (const [f, files] of s.dvUpdatesFiles) { w.beInt(f); w.set(files); }
  }
  w.map(info.userData);
  w.beInt(FOOTER_MAGIC); w.beInt(0);
  const body = w.out();
  const crc = crc32(body);
  const out = new Uint8Array(body.length + 8);
  out.set(body);
  new DataView(out.buffer).setBigUint64(body.length, BigInt(crc), false);
  return out;
}

/** The commit file name of an index: segments_<generation in base 36>, the generation being the header's suffix. */
export const fileName = (info) => "segments_" + info.suffix;

/** Whether a file of the index belongs to segment `name` (its own files and its generation files, like _3_1.liv). */
export const belongsTo = (file, name) => file.startsWith(name + ".") || file.startsWith(name + "_");

/** The commit of `info` with only the segments in `keep` (names). */
export function subset(info, keep) {
  const k = new Set(keep);
  const segments = info.segments.filter((s) => k.has(s.name));
  if (segments.length !== k.size) throw new Error("unknown segment in " + [...k].join(","));
  return { ...info, segments };
}

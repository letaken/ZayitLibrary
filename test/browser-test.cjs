// Runs segments.mjs in Chromium on the real commit file and checks that its output matches Node's, byte for byte
// apart from the random commit id (bytes 4+1+8+4 .. +16 of the header) and the checksum.
const { chromium } = require("playwright");
const fs = require("fs"), path = require("path");
(async () => {
  const src = fs.readFileSync(path.join(__dirname, "../web/segments.mjs"), "utf8");
  const commit = fs.readFileSync(path.join(__dirname, "../build/idx/all/segments_1"));
  const b = await chromium.launch();
  const p = await b.newPage();
  await p.setContent("<html><body></body></html>");
  const out = await p.evaluate(async ({ src, bytes }) => {
    const url = URL.createObjectURL(new Blob([src], { type: "text/javascript" }));
    const m = await import(url);
    const info = m.parse(new Uint8Array(bytes));
    const small = m.subset(info, ["_2", "_4", "_6"]);
    return { name: m.fileName(small), bytes: Array.from(m.write(small, () => new Uint8Array(16))) };
  }, { src, bytes: Array.from(commit) });
  await b.close();
  const { parse, write, subset } = await import("../web/segments.mjs");
  const node = write(subset(parse(new Uint8Array(commit)), ["_2", "_4", "_6"]), () => new Uint8Array(16));
  const same = Buffer.compare(Buffer.from(out.bytes), Buffer.from(node)) === 0;
  console.log(`browser wrote ${out.name}, ${out.bytes.length} bytes; same as Node: ${same}`);
  fs.writeFileSync(path.join(__dirname, "../build/idx/subset/" + out.name), Buffer.from(out.bytes));
  process.exit(same ? 0 : 1);
})();

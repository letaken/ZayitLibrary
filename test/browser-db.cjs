// Builds seforim.db in Chromium the way the page will: sql.js, the packs fetched over HTTP, assemble-db.mjs. The packs
// and the scripts are served from a fake origin; the result is POSTed back and saved.
//   node browser-db.cjs SQLJS_DIST PACK_DIR OUT_DB BOOK_ID...
const { chromium } = require("playwright");
const fs = require("fs"), path = require("path");

const [dist, packDir, out, ...ids] = process.argv.slice(2);
const files = {
  "/sql-wasm.js": [path.join(dist, "sql-wasm.js"), "text/javascript"],
  "/sql-wasm.wasm": [path.join(dist, "sql-wasm.wasm"), "application/wasm"],
  "/assemble-db.mjs": [path.join(__dirname, "../web/assemble-db.mjs"), "text/javascript"],
};
(async () => {
  const browser = await chromium.launch();
  const page = await browser.newPage();
  page.on("console", (m) => console.log("  page:", m.text()));
  await page.route("http://pack.test/**", async (route) => {
    const u = new URL(route.request().url());
    if (route.request().method() === "POST") {
      // the result in parts: one request body must stay under what the browser protocol carries in one message
      fs.writeFileSync(out, route.request().postDataBuffer(), { flag: u.searchParams.get("part") === "0" ? "w" : "a" });
      return route.fulfill({ status: 200, body: "ok" });
    }
    if (u.pathname === "/") return route.fulfill({ status: 200, contentType: "text/html", body: "<!doctype html><script src='/sql-wasm.js'></script>" });
    const f = files[u.pathname] || (u.pathname.startsWith("/packs/") && [path.join(packDir, path.basename(u.pathname)), "application/octet-stream"]);
    if (!f || !fs.existsSync(f[0])) return route.fulfill({ status: 404 });
    route.fulfill({ status: 200, contentType: f[1], body: fs.readFileSync(f[0]) });
  });
  await page.goto("http://pack.test/");
  const r = await page.evaluate(async (ids) => {
    const t0 = performance.now();
    const SQL = await initSqlJs({ locateFile: (f) => "/" + f });
    const { assemble } = await import("/assemble-db.mjs");
    const get = async (n) => new Uint8Array(await (await fetch("/packs/" + n)).arrayBuffer());
    const core = await get("core.sqlite");
    const t1 = performance.now();
    let n = 0;
    const db = await assemble(SQL, core, ids.map(Number), (id) => get(`book-${id}.sqlite`), (m) => { if (++n % 200 === 0 || !m.startsWith("book")) console.log(m); });
    const t2 = performance.now();
    const PART = 64 << 20;
    for (let i = 0, k = 0; i < db.length; i += PART, k++) await fetch("/result?part=" + k, { method: "POST", body: db.subarray(i, i + PART) });
    return { bytes: db.length, download: Math.round(t1 - t0), build: Math.round(t2 - t1), heap: performance.memory ? Math.round(performance.memory.usedJSHeapSize / 1e6) : null };
  }, ids);
  console.log(`built ${r.bytes.toLocaleString()} bytes: loading sql.js and the core ${r.download} ms, fetching the packs and assembling ${r.build} ms, JS heap ${r.heap} MB`);
  await browser.close();
})();

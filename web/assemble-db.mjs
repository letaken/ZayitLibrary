// Builds seforim.db in the browser from the core pack and the packs of the chosen books, with sql.js (SQLite in
// WebAssembly). The statements are zayit-subset's Builder's: the packs are ATTACHed one by one and their rows copied,
// links kept only between books of the library, then the indexes and views, VACUUM and ANALYZE.

const BOOK_TABLES = [
  "book", "line", "tocEntry", "alt_toc_structure", "alt_toc_entry", "line_toc", "line_alt_toc",
  "book_acronym", "book_author", "book_topic", "book_pub_date", "book_pub_place", "book_edition", "book_has_links",
];
const SHARED = ["schema_meta", "connection_type", "source", "license", "edition", "author", "author_alias", "author_bio", "topic", "pub_date", "pub_place"];

/**
 * @param SQL   the sql.js module (initSqlJs's result)
 * @param core  bytes of core.sqlite
 * @param ids   the chosen books
 * @param fetchPack async (id) => bytes of the book's pack: fetched one at a time, so only one pack is held at once
 * @param log   progress messages
 * @returns     bytes of the new seforim.db
 */
export async function assemble(SQL, core, ids, fetchPack, log = () => {}) {
  const db = new SQL.Database();
  const run = (sql, params) => db.run(sql, params);
  const all = (sql) => { const r = db.exec(sql); return r.length ? r[0].values : []; };
  for (const p of ["PRAGMA page_size=4096", "PRAGMA journal_mode=OFF", "PRAGMA synchronous=OFF", "PRAGMA foreign_keys=OFF", "PRAGMA temp_store=MEMORY"]) run(p);

  // sql.js keeps every database as a file in one in-memory file system (Database.filename): a pack opened as a
  // database of its own can be ATTACHed to the new one by that name.
  const coreDb = new SQL.Database(core);
  run("ATTACH DATABASE ? AS core", [coreDb.filename]);
  const schema = all("SELECT kind, sql FROM core.pack_schema ORDER BY seq");
  for (const [kind, sql] of schema) if (kind === "table") run(sql);
  for (const t of SHARED) run(`INSERT INTO ${t} SELECT * FROM core.${t}`);

  run("CREATE TEMP TABLE keep_book(id INTEGER PRIMARY KEY)");
  for (const id of ids) run("INSERT INTO keep_book VALUES (?)", [id]);

  // Each book's rows; its links and default commentators wait until every book is in, to keep only those inside the library
  let first = true;
  for (const id of ids) {
    const packDb = new SQL.Database(await fetchPack(id));
    run("ATTACH DATABASE ? AS pack", [packDb.filename]);
    for (const t of BOOK_TABLES) run(`INSERT INTO ${t} SELECT * FROM pack.${t}`);
    run("INSERT OR IGNORE INTO tocText SELECT * FROM pack.tocText");
    if (first) {
      run("CREATE TEMP TABLE pending_link AS SELECT * FROM pack.link WHERE 0");
      run("CREATE TEMP TABLE pending_commentator AS SELECT * FROM pack.default_commentator WHERE 0");
      run("CREATE TEMP TABLE pending_targum AS SELECT * FROM pack.default_targum WHERE 0");
      first = false;
    }
    run("INSERT INTO temp.pending_link SELECT * FROM pack.link WHERE targetBookId IN (SELECT id FROM keep_book)");
    run("INSERT INTO temp.pending_commentator SELECT * FROM pack.default_commentator");
    run("INSERT INTO temp.pending_targum SELECT * FROM pack.default_targum");
    run("DETACH DATABASE pack");
    packDb.close();
    log(`book ${id}`);
  }

  // Categories: every ancestor of a kept book's category, as Builder
  run("CREATE TEMP TABLE keep_cat(id INTEGER PRIMARY KEY)");
  run(`INSERT OR IGNORE INTO keep_cat SELECT cc.ancestorId FROM core.category_closure cc JOIN book b ON b.categoryId = cc.descendantId`);
  run("INSERT OR IGNORE INTO keep_cat SELECT categoryId FROM book");
  run("INSERT INTO category SELECT * FROM core.category WHERE id IN (SELECT id FROM keep_cat)");
  run(`INSERT INTO category_closure SELECT * FROM core.category_closure
       WHERE ancestorId IN (SELECT id FROM keep_cat) AND descendantId IN (SELECT id FROM keep_cat)`);

  if (!first) {
    run("INSERT INTO link SELECT * FROM temp.pending_link ORDER BY id");
    run("INSERT INTO default_commentator SELECT * FROM temp.pending_commentator WHERE commentatorBookId IN (SELECT id FROM keep_book)");
    run("INSERT INTO default_targum SELECT * FROM temp.pending_targum WHERE targumBookId IN (SELECT id FROM keep_book)");
  }
  run("DETACH DATABASE core");
  coreDb.close();

  log("indexes");
  for (const [kind, sql] of schema) if (kind !== "table") run(sql);
  log("VACUUM");
  run("VACUUM");
  run("ANALYZE");
  const bytes = db.export();
  db.close();
  return bytes;
}

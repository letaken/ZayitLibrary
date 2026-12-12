#!/usr/bin/env python3
"""The reference: seforim.db for BOOK_IDs built from the full library with zayit-subset's Builder statements (whole
books: plan.keep = plan.full = plan.chosen, no partly linked books).   python3 -I reference_db.py SEFORIM_DB OUT BOOK_ID...
"""
import os, sqlite3, sys

src, out, *ids = sys.argv[1:]
b = ",".join(str(int(i)) for i in ids)
if os.path.exists(out):
    os.remove(out)
c = sqlite3.connect(f"file:{out}", uri=True)
s = c.cursor()
for p in ["PRAGMA page_size=4096", "PRAGMA journal_mode=OFF", "PRAGMA synchronous=OFF", "PRAGMA foreign_keys=OFF", "PRAGMA temp_store=MEMORY"]:
    s.execute(p)
s.execute("ATTACH DATABASE ? AS src", (f"file:{os.path.abspath(src)}?mode=ro",))
for (sql,) in s.execute("SELECT sql FROM src.sqlite_master WHERE type='table' AND sql IS NOT NULL AND name NOT LIKE 'sqlite_%' ORDER BY rowid").fetchall():
    s.execute(sql)
steps = [
    "CREATE TEMP TABLE keep_book(id INTEGER PRIMARY KEY)",
    f"INSERT INTO keep_book SELECT id FROM src.book WHERE id IN ({b})",
    "CREATE TEMP TABLE keep_cat(id INTEGER PRIMARY KEY)",
    """INSERT OR IGNORE INTO keep_cat SELECT cc.ancestorId FROM src.category_closure cc JOIN src.book b ON b.categoryId = cc.descendantId
       WHERE b.id IN (SELECT id FROM keep_book)""",
    "INSERT OR IGNORE INTO keep_cat SELECT categoryId FROM src.book WHERE id IN (SELECT id FROM keep_book)",
    "INSERT INTO category SELECT * FROM src.category WHERE id IN (SELECT id FROM keep_cat)",
    """INSERT INTO category_closure SELECT * FROM src.category_closure
       WHERE ancestorId IN (SELECT id FROM keep_cat) AND descendantId IN (SELECT id FROM keep_cat)""",
] + [f"INSERT INTO {t} SELECT * FROM src.{t}" for t in ["connection_type", "schema_meta", "source", "license", "edition", "author",
                                                       "author_alias", "author_bio", "topic", "pub_date", "pub_place"]] + [
    "INSERT INTO book SELECT * FROM src.book WHERE id IN (SELECT id FROM keep_book)",
    "CREATE TEMP TABLE keep_line(id INTEGER PRIMARY KEY)",
    f"INSERT OR IGNORE INTO keep_line SELECT l.id FROM src.line l WHERE l.bookId IN ({b})",
    "INSERT INTO line SELECT * FROM src.line WHERE id IN (SELECT id FROM keep_line)",
    "INSERT INTO tocEntry SELECT * FROM src.tocEntry WHERE bookId IN (SELECT id FROM keep_book)",
    "INSERT INTO tocText SELECT * FROM src.tocText WHERE id IN (SELECT textId FROM tocEntry)",
    "INSERT INTO line_toc SELECT lt.* FROM line l JOIN src.line_toc lt ON lt.lineId = l.id",
    "INSERT INTO alt_toc_structure SELECT * FROM src.alt_toc_structure WHERE bookId IN (SELECT id FROM keep_book)",
    "INSERT INTO alt_toc_entry SELECT * FROM src.alt_toc_entry WHERE structureId IN (SELECT id FROM alt_toc_structure)",
    "INSERT OR IGNORE INTO tocText SELECT * FROM src.tocText WHERE id IN (SELECT textId FROM alt_toc_entry)",
    "INSERT INTO line_alt_toc SELECT la.* FROM line l JOIN src.line_alt_toc la ON la.lineId = l.id",
] + [f"INSERT INTO {t} SELECT * FROM src.{t} WHERE bookId IN (SELECT id FROM keep_book)"
     for t in ["book_acronym", "book_author", "book_topic", "book_pub_date", "book_pub_place", "book_edition", "book_has_links"]] + [
    """INSERT INTO default_commentator SELECT * FROM src.default_commentator
       WHERE bookId IN (SELECT id FROM keep_book) AND commentatorBookId IN (SELECT id FROM keep_book)""",
    """INSERT INTO default_targum SELECT * FROM src.default_targum
       WHERE bookId IN (SELECT id FROM keep_book) AND targumBookId IN (SELECT id FROM keep_book)""",
    """INSERT INTO link SELECT k.* FROM src.link k
       WHERE k.sourceBookId IN (SELECT id FROM keep_book) AND k.targetBookId IN (SELECT id FROM keep_book)
         AND k.sourceLineId IN (SELECT id FROM keep_line) AND k.targetLineId IN (SELECT id FROM keep_line)""",
]
for sql in steps:
    s.execute(sql)
for (sql,) in s.execute("SELECT sql FROM src.sqlite_master WHERE type IN ('index','view','trigger') AND sql IS NOT NULL ORDER BY CASE type WHEN 'index' THEN 0 ELSE 1 END, rowid").fetchall():
    s.execute(sql)
c.commit()
s.execute("DETACH DATABASE src")
s.execute("VACUUM")
s.execute("ANALYZE")
c.close()
print(f"reference: {os.path.getsize(out):,} bytes")

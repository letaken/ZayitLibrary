#!/usr/bin/env python3
"""The packer's step for seforim.db: a core pack (the schema and the tables every library shares) and one pack per
book (its rows of every per-book table), each a small SQLite file that the page ATTACHes and copies from, with the
same statements as zayit-subset's Builder.

    python3 -I db_packs.py SEFORIM_DB OUT_DIR [BOOK_ID ...]     (no ids: every book)
"""
import os
import sqlite3
import sys

# Copied whole into the core pack: small, and shared by every book (Builder copies them whole too). The categories are
# filtered when the library is assembled.
SHARED = ["schema_meta", "connection_type", "source", "license", "edition", "author", "author_alias", "author_bio",
          "topic", "pub_date", "pub_place", "category", "category_closure"]

# Per book: table -> the rows of book ?. Builder's statements, cut to one book. The links are the book's as a source
# (each link once, in its source book's pack); the page keeps those whose target is also in the library.
PER_BOOK = {
    "book": "SELECT * FROM src.book WHERE id = :b",
    "line": "SELECT * FROM src.line WHERE bookId = :b",
    "tocEntry": "SELECT * FROM src.tocEntry WHERE bookId = :b",
    "alt_toc_structure": "SELECT * FROM src.alt_toc_structure WHERE bookId = :b",
    "alt_toc_entry": "SELECT e.* FROM src.alt_toc_entry e JOIN src.alt_toc_structure s ON s.id = e.structureId WHERE s.bookId = :b",
    "tocText": """SELECT * FROM src.tocText WHERE id IN (SELECT textId FROM src.tocEntry WHERE bookId = :b)
                  OR id IN (SELECT e.textId FROM src.alt_toc_entry e JOIN src.alt_toc_structure s ON s.id = e.structureId WHERE s.bookId = :b)""",
    "line_toc": "SELECT lt.* FROM src.line_toc lt JOIN src.line l ON l.id = lt.lineId WHERE l.bookId = :b",
    "line_alt_toc": "SELECT la.* FROM src.line_alt_toc la JOIN src.line l ON l.id = la.lineId WHERE l.bookId = :b",
    "book_acronym": "SELECT * FROM src.book_acronym WHERE bookId = :b",
    "book_author": "SELECT * FROM src.book_author WHERE bookId = :b",
    "book_topic": "SELECT * FROM src.book_topic WHERE bookId = :b",
    "book_pub_date": "SELECT * FROM src.book_pub_date WHERE bookId = :b",
    "book_pub_place": "SELECT * FROM src.book_pub_place WHERE bookId = :b",
    "book_edition": "SELECT * FROM src.book_edition WHERE bookId = :b",
    "book_has_links": "SELECT * FROM src.book_has_links WHERE bookId = :b",
    "default_commentator": "SELECT * FROM src.default_commentator WHERE bookId = :b",
    "default_targum": "SELECT * FROM src.default_targum WHERE bookId = :b",
    "link": "SELECT * FROM src.link WHERE sourceBookId = :b",
}


def create(path, src_db, tables):
    if os.path.exists(path):
        os.remove(path)
    c = sqlite3.connect(f"file:{path}", uri=True)
    c.execute("PRAGMA journal_mode=OFF")
    c.execute("PRAGMA page_size=4096")
    c.execute("ATTACH DATABASE ? AS src", (f"file:{os.path.abspath(src_db)}?mode=ro",))
    for t in tables:
        sql, = c.execute("SELECT sql FROM src.sqlite_master WHERE type='table' AND name=?", (t,)).fetchone()
        c.execute(sql)
    return c


def main():
    src, out, *ids = sys.argv[1:]
    os.makedirs(out, exist_ok=True)
    ro = sqlite3.connect(f"file:{src}?mode=ro", uri=True)
    books = [int(i) for i in ids] or [r[0] for r in ro.execute("SELECT id FROM book ORDER BY id")]

    # Core: the schema in the order Builder replays it (tables; then indexes, then views and triggers), and the shared tables
    c = create(os.path.join(out, "core.sqlite"), src, SHARED)
    c.execute("CREATE TABLE pack_schema(seq INTEGER PRIMARY KEY, kind TEXT, sql TEXT)")
    c.executemany("INSERT INTO pack_schema(kind, sql) VALUES (?, ?)", ro.execute(
        "SELECT type, sql FROM sqlite_master WHERE sql IS NOT NULL AND name NOT LIKE 'sqlite_%' "
        "ORDER BY CASE type WHEN 'table' THEN 0 WHEN 'index' THEN 1 ELSE 2 END, rowid"))
    for t in SHARED:
        c.execute(f"INSERT INTO {t} SELECT * FROM src.{t}")
    c.commit()
    c.execute("DETACH DATABASE src")
    c.execute("VACUUM")
    c.close()

    for b in books:
        p = os.path.join(out, f"book-{b}.sqlite")
        c = create(p, src, PER_BOOK)
        for t, q in PER_BOOK.items():
            c.execute(f"INSERT INTO {t} {q}", {"b": b})
        c.commit()
        c.execute("DETACH DATABASE src")
        c.execute("VACUUM")
        c.close()
        print(f"book {b}: {os.path.getsize(p):,} bytes")


if __name__ == "__main__":
    main()

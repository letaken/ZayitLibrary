#!/usr/bin/env python3
"""Compares two seforim.db: integrity, the same schema, and every table's rows as a set.   compare_db.py A B"""
import hashlib, sqlite3, sys

a, b = (sqlite3.connect(f"file:{p}?mode=ro", uri=True) for p in sys.argv[1:3])
ok = True
for name, db in (("assembled", a), ("reference", b)):
    r = db.execute("PRAGMA integrity_check").fetchone()[0]
    print(f"{name} integrity_check: {r}")
    ok &= r == "ok"
schema = lambda db: sorted(db.execute("SELECT type, name, tbl_name, sql FROM sqlite_master WHERE name NOT LIKE 'sqlite_%'").fetchall())
same = schema(a) == schema(b)
print("schema:", "same" if same else "DIFFERENT")
ok &= same
for (t,) in b.execute("SELECT name FROM sqlite_master WHERE type='table' AND name NOT LIKE 'sqlite_%' ORDER BY name"):
    def digest(db):
        h = hashlib.sha256()
        rows = sorted(repr(r) for r in db.execute(f'SELECT * FROM "{t}"'))
        for r in rows:
            h.update(r.encode())
        return len(rows), h.hexdigest()[:12]
    x, y = digest(a), digest(b)
    ok &= x == y
    print(f"{'same ' if x == y else 'DIFF '} {t}: {x[0]:,} rows" + ("" if x == y else f" vs {y[0]:,}"))
print("RESULT:", "OK" if ok else "FAILED")
sys.exit(0 if ok else 1)

import java.nio.file.*;
import java.util.*;
import org.apache.lucene.document.IntPoint;
import org.apache.lucene.index.*;
import org.apache.lucene.search.*;
import org.apache.lucene.store.FSDirectory;

/**
 * Checks a search index assembled from per-book segments against the one zayit-subset's Builder makes for the same
 * books (the original's documents of those books, without vectors, merged into one segment: built here as CONTROL).
 * CheckIndex; the same documents; and for hundreds of terms of each searched field, and pairs of them, the same hits
 * with the same scores.   VerifyText ORIGINAL ASSEMBLED CONTROL_DIR GROUP,GROUP,...   (a group: book:ID or author:ID)
 */
public class VerifyText {
  static long timeX, timeY;
  public static void main(String[] a) throws Exception {
    Set<String> groups = new HashSet<>(Arrays.asList(a[3].split(",")));
    int[] books = groups.stream().filter(g -> g.startsWith("book:")).mapToInt(g -> Integer.parseInt(g.substring(5))).toArray();
    Path control = Paths.get(a[2]);
    buildControl(Paths.get(a[0]), control, groups);

    try (CheckIndex c = new CheckIndex(FSDirectory.open(Paths.get(a[1])))) {
      CheckIndex.Status st = c.checkIndex();
      System.out.println("CheckIndex: " + (st.clean ? "clean" : "NOT CLEAN") + ", " + st.numSegments + " segments");
      if (!st.clean) System.exit(1);
    }
    boolean ok = true;
    try (DirectoryReader x = DirectoryReader.open(FSDirectory.open(Paths.get(a[1])));
         DirectoryReader y = DirectoryReader.open(FSDirectory.open(control))) {
      IndexSearcher sx = new IndexSearcher(x), sy = new IndexSearcher(y);
      sx.setQueryCache(null); sy.setQueryCache(null);
      System.out.println("documents: assembled " + x.numDocs() + ", control " + y.numDocs());
      ok &= x.numDocs() == y.numDocs();
      Random r = new Random(7);
      for (int warm = 0; warm < 2; warm++) for (Term t : sample(y, "text", 200, new Random(warm))) { hits(sx, new TermQuery(t)); hits(sy, new TermQuery(t)); }
      for (String field : new String[]{"text", "text_ng4", "title", "q", "type"}) {
        List<Term> terms = sample(y, field, 300, r);
        if (terms.isEmpty()) continue;
        int same = 0, total = 0;
        List<Query> queries = new ArrayList<>();
        for (Term t : terms) queries.add(new TermQuery(t));
        for (int i = 0; i + 1 < terms.size() && i < 200; i += 2)
          queries.add(new BooleanQuery.Builder().add(new TermQuery(terms.get(i)), BooleanClause.Occur.SHOULD).add(new TermQuery(terms.get(i + 1)), BooleanClause.Occur.SHOULD).build());
        for (Query q : queries) {
          total++;
          long t0 = System.nanoTime();
          Map<String, Float> hx = hits(sx, q);
          long t1 = System.nanoTime();
          Map<String, Float> hy = hits(sy, q);
          long t2 = System.nanoTime();
          timeX += t1 - t0; timeY += t2 - t1;
          if (hx.equals(hy)) same++;
          else if (total - same <= 3) System.out.println("  DIFF " + q);
        }
        System.out.printf("%s: %d/%d queries with the same hits and scores%n", field, same, total);
        ok &= same == total;
      }
      // a book's lines, the way the reader filters a search to books
      for (int b : books) {
        Query q = IntPoint.newExactQuery("book_id", b);
        if (sx.count(q) != sy.count(q)) { ok = false; System.out.println("  DIFF book_id=" + b); }
      }
    }
    System.out.printf("search time, all queries: assembled %.0f ms, control %.0f ms%n", timeX / 1e6, timeY / 1e6);
    System.out.println(ok ? "RESULT: OK" : "RESULT: FAILED");
    System.exit(ok ? 0 : 1);
  }

  /** Up to [n] terms of [field] with at most 20,000 documents, spread over the terms dictionary. */
  static List<Term> sample(IndexReader r, String field, int n, Random rnd) throws Exception {
    Terms terms = MultiTerms.getTerms(r, field);
    List<Term> all = new ArrayList<>();
    if (terms == null) return all;
    TermsEnum te = terms.iterator();
    while (te.next() != null) if (te.docFreq() <= 20000) all.add(new Term(field, te.term().utf8ToString()));
    Collections.shuffle(all, rnd);
    return all.subList(0, Math.min(n, all.size()));
  }

  /** Every hit: its document's identity (line or book title) and its score, rounded to float precision. */
  static Map<String, Float> hits(IndexSearcher s, Query q) throws Exception {
    Map<String, Float> m = new HashMap<>();
    StoredFields f = s.getIndexReader().storedFields();
    for (ScoreDoc d : s.search(q, 100000).scoreDocs) {
      var doc = f.document(d.doc);
      String id = doc.get("line_id") != null ? "line:" + doc.get("line_id") : doc.get("author_id") != null ? "author:" + doc.get("author_id") : "book:" + doc.get("book_id");
      m.put(id, d.score);
    }
    return m;
  }

  /** zayit-subset's Builder.filterIndex: the original's documents of [groups], without vectors, merged into one segment. */
  static void buildControl(Path src, Path dst, Set<String> groups) throws Exception {
    SplitIndex.deleteTree(dst);
    try (DirectoryReader r = DirectoryReader.open(FSDirectory.open(src))) {
      SplitIndex.sort = r.leaves().get(0).reader().getMetaData().sort();
      List<SplitIndex.Part> parts = new ArrayList<>();
      for (LeafReaderContext ctx : r.leaves()) parts.add(new SplitIndex.Part((CodecReader) ctx.reader(), SplitIndex.groups((CodecReader) ctx.reader(), true)));
      IndexWriterConfig c = new IndexWriterConfig().setOpenMode(IndexWriterConfig.OpenMode.CREATE).setRAMBufferSizeMB(256);
      if (SplitIndex.sort != null) c.setIndexSort(SplitIndex.sort);
      try (IndexWriter w = new IndexWriter(FSDirectory.open(dst), c)) { // Builder's writer: default merge policy, one segment
        w.addIndexes(SplitIndex.keep(parts, groups, true).toArray(new CodecReader[0]));
        w.forceMerge(1);
        w.commit();
      }
    }
  }
}

import java.nio.file.*;
import java.util.*;
import org.apache.lucene.document.IntPoint;
import org.apache.lucene.document.Document;
import org.apache.lucene.index.*;
import org.apache.lucene.search.*;
import org.apache.lucene.store.FSDirectory;

/**
 * Checks a vector index assembled from per-book segments against the original: for random lines of the chosen books,
 * the exact top 10 among those books (brute force over the original's vectors) against (a) the assembled index's
 * HNSW search and (b) the original's HNSW search filtered to the same books. Usage: VerifyVectors ORIGINAL SUBSET BOOK,BOOK,...
 */
public class VerifyVectors {
  record Vec(int lineId, byte[] v) {}

  public static void main(String[] a) throws Exception {
    Set<Integer> books = new HashSet<>();
    for (String s : a[2].split(",")) books.add(Integer.parseInt(s));
    try (DirectoryReader orig = DirectoryReader.open(FSDirectory.open(Paths.get(a[0])));
         DirectoryReader sub = DirectoryReader.open(FSDirectory.open(Paths.get(a[1])))) {
      System.out.println("subset commit: " + sub.getIndexCommit().getUserData() + ", " + sub.leaves().size() + " segments, " + sub.numDocs() + " docs");
      IndexSearcher so = new IndexSearcher(orig), ss = new IndexSearcher(sub);
      Query inBooks = IntPoint.newSetQuery("book_id", books.stream().mapToInt(Integer::intValue).toArray());
      int expected = so.count(inBooks);
      System.out.println("documents of the chosen books: original " + expected + ", subset " + sub.numDocs());
      boolean ok = expected == sub.numDocs();
      for (String field : new String[]{"vec", "vec_base"}) {
        // the chosen books' vectors in the original, by line id
        List<Vec> all = new ArrayList<>();
        for (LeafReaderContext l : orig.leaves()) {
          ByteVectorValues vv = l.reader().getByteVectorValues(field);
          if (vv == null) continue;
          StoredFields sf = l.reader().storedFields();
          KnnVectorValues.DocIndexIterator it = vv.iterator();
          for (int d = it.nextDoc(); d != DocIdSetIterator.NO_MORE_DOCS; d = it.nextDoc()) {
            Document doc = sf.document(d);
            if (!books.contains(doc.getField("book_id").numericValue().intValue())) continue;
            all.add(new Vec(doc.getField("line_id").numericValue().intValue(), vv.vectorValue(it.index()).clone()));
          }
        }
        if (all.isEmpty()) { System.out.println(field + ": no vectors in these books"); continue; }
        Random r = new Random(42);
        int queries = 50, k = 10;
        double recallSub = 0, recallOrig = 0;
        for (int q = 0; q < queries; q++) {
          byte[] query = all.get(r.nextInt(all.size())).v();
          Set<Integer> truth = exact(all, query, k);
          recallSub += overlap(truth, ids(ss, new KnnByteVectorQuery(field, query, k)), k);
          recallOrig += overlap(truth, ids(so, new KnnByteVectorQuery(field, query, k, inBooks)), k);
        }
        System.out.printf("%s: %d vectors; recall@%d vs exact: assembled %.3f, original filtered %.3f%n",
            field, all.size(), k, recallSub / queries, recallOrig / queries);
        ok &= recallSub / queries >= recallOrig / queries - 0.02;
      }
      System.out.println(ok ? "RESULT: OK" : "RESULT: FAILED");
    }
  }

  static Set<Integer> exact(List<Vec> all, byte[] q, int k) {
    PriorityQueue<double[]> top = new PriorityQueue<>(Comparator.comparingDouble(x -> x[0]));
    for (Vec v : all) {
      top.add(new double[]{VectorSimilarityFunction.COSINE.compare(q, v.v()), v.lineId()});
      if (top.size() > k) top.poll();
    }
    Set<Integer> s = new HashSet<>();
    for (double[] x : top) s.add((int) x[1]);
    return s;
  }

  static Set<Integer> ids(IndexSearcher s, Query q) throws Exception {
    Set<Integer> out = new HashSet<>();
    StoredFields sf = s.getIndexReader().storedFields();
    for (ScoreDoc d : s.search(q, 10).scoreDocs) out.add(sf.document(d.doc).getField("line_id").numericValue().intValue());
    return out;
  }

  static double overlap(Set<Integer> truth, Set<Integer> got, int k) {
    int n = 0;
    for (int x : got) if (truth.contains(x)) n++;
    return (double) n / Math.min(k, truth.size());
  }
}

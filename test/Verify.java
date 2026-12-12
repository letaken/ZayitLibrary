import java.nio.file.*;
import java.util.*;
import org.apache.lucene.analysis.standard.StandardAnalyzer;
import org.apache.lucene.index.*;
import org.apache.lucene.queryparser.classic.QueryParser;
import org.apache.lucene.search.*;
import org.apache.lucene.store.FSDirectory;

/** Opens the index the browser-side script assembled, checks it with CheckIndex, and compares searches with the
 *  control index built directly from the same books. Usage: Verify SUBSET CONTROL */
public class Verify {
  static List<String> hits(IndexSearcher s, String q) throws Exception {
    Query query = new QueryParser("text", new StandardAnalyzer()).parse(q);
    List<String> out = new ArrayList<>();
    StoredFields f = s.getIndexReader().storedFields();
    for (ScoreDoc d : s.search(query, 100000).scoreDocs) out.add(f.document(d.doc).get("line_id"));
    Collections.sort(out);
    return out;
  }

  public static void main(String[] a) throws Exception {
    try (CheckIndex c = new CheckIndex(FSDirectory.open(Paths.get(a[0])))) {
      c.setLevel(CheckIndex.Level.MIN_LEVEL_FOR_SLOW_CHECKS);
      CheckIndex.Status st = c.checkIndex();
      System.out.println("CheckIndex clean: " + st.clean + ", segments: " + st.numSegments);
      if (!st.clean) System.exit(1);
    }
    try (DirectoryReader sub = DirectoryReader.open(FSDirectory.open(Paths.get(a[0])));
         DirectoryReader ctl = DirectoryReader.open(FSDirectory.open(Paths.get(a[1])))) {
      System.out.println("user data: " + sub.getIndexCommit().getUserData());
      IndexSearcher s1 = new IndexSearcher(sub), s2 = new IndexSearcher(ctl);
      boolean ok = sub.numDocs() == ctl.numDocs();
      System.out.println("docs: subset " + sub.numDocs() + ", control " + ctl.numDocs());
      for (String q : new String[]{"אלהים", "\"השמים ואת הארץ\"", "שבת AND קודש", "מילהנדירה3", "מילהנדירה5", "מילהנדירה7", "ובהו~"}) {
        List<String> x = hits(s1, q), y = hits(s2, q);
        boolean same = x.equals(y);
        ok &= same;
        System.out.println((same ? "same  " : "DIFF  ") + q + ": " + x.size() + " / " + y.size());
      }
      // a range on a point field and a doc-values sort, the way a reader asks for lines of a book
      Query inBook = org.apache.lucene.document.IntPoint.newExactQuery("book_id", 3);
      int n1 = s1.count(inBook), n2 = s2.count(inBook);
      ok &= n1 == n2;
      System.out.println((n1 == n2 ? "same  " : "DIFF  ") + "book_id=3: " + n1 + " / " + n2);
      System.out.println(ok ? "RESULT: OK" : "RESULT: FAILED");
      if (!ok) System.exit(1);
    }
  }
}

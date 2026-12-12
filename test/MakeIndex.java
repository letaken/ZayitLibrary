import java.nio.file.*;
import java.util.*;
import org.apache.lucene.analysis.standard.StandardAnalyzer;
import org.apache.lucene.document.*;
import org.apache.lucene.index.*;
import org.apache.lucene.store.FSDirectory;

/** A stand-in for the packer: one index in which every "book" is a segment of its own, and a control index built
 *  directly from a few books only, to compare searches against. Usage: MakeIndex OUT_ALL OUT_CONTROL BOOKS... */
public class MakeIndex {
  static final String[] WORDS = {"בראשית","ברא","אלהים","את","השמים","ואת","הארץ","והארץ","היתה","תהו","ובהו","וחשך","על","פני","תהום","ורוח","מרחפת","המים","ויאמר","יהי","אור","ויהי","וירא","כי","טוב","ויבדל","בין","החשך","שבת","קודש"};

  static void addBook(IndexWriter w, int book) throws Exception {
    Random r = new Random(book);
    int lines = 200 + r.nextInt(800);
    for (int i = 0; i < lines; i++) {
      StringBuilder sb = new StringBuilder();
      int n = 5 + r.nextInt(20);
      for (int k = 0; k < n; k++) sb.append(WORDS[r.nextInt(WORDS.length)]).append(' ');
      if (r.nextInt(50) == 0) sb.append("מילהנדירה").append(book);
      int lineId = book * 100000 + i;
      Document d = new Document();
      d.add(new IntPoint("book_id", book));
      d.add(new StoredField("book_id", book));
      d.add(new IntPoint("line_id", lineId));
      d.add(new StoredField("line_id", lineId));
      d.add(new StringField("type", "line", Field.Store.YES));
      d.add(new TextField("text", sb.toString(), Field.Store.NO));
      d.add(new NumericDocValuesField("line_index", i));
      w.addDocument(d);
    }
  }

  static IndexWriterConfig cfg() {
    IndexWriterConfig c = new IndexWriterConfig(new StandardAnalyzer());
    c.setMergePolicy(NoMergePolicy.INSTANCE);
    c.setUseCompoundFile(true);
    c.setOpenMode(IndexWriterConfig.OpenMode.CREATE);
    return c;
  }

  public static void main(String[] a) throws Exception {
    int[] all = java.util.stream.IntStream.rangeClosed(1, 12).toArray();
    try (IndexWriter w = new IndexWriter(FSDirectory.open(Paths.get(a[0])), cfg())) {
      for (int b : all) { addBook(w, b); w.flush(); } // one segment per book
      w.setLiveCommitData(Map.of("library", "poc").entrySet());
      w.commit();
    }
    try (IndexWriter w = new IndexWriter(FSDirectory.open(Paths.get(a[1])), cfg())) {
      for (int i = 2; i < a.length; i++) addBook(w, Integer.parseInt(a[i]));
      w.commit();
    }
    try (DirectoryReader r = DirectoryReader.open(FSDirectory.open(Paths.get(a[0])))) {
      for (LeafReaderContext l : r.leaves()) {
        SegmentReader s = (SegmentReader) l.reader();
        int book = s.storedFields().document(0).getField("book_id").numericValue().intValue();
        System.out.println("segment " + s.getSegmentName() + " book " + book + " docs " + s.maxDoc());
      }
    }
  }
}

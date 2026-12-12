import java.nio.file.*;
import java.util.*;
import org.apache.lucene.index.*;
import org.apache.lucene.search.*;
import org.apache.lucene.store.FSDirectory;

/** Prints what an index holds: commit, segments (codec, sort, size), fields, and a sample document of each type. */
public class InspectIndex {
  public static void main(String[] a) throws Exception {
    try (DirectoryReader r = DirectoryReader.open(FSDirectory.open(Paths.get(a[0])))) {
      SegmentInfos sis = SegmentInfos.readLatestCommit(r.directory());
      System.out.println("commit " + sis.getSegmentsFileName() + " user data " + sis.getUserData() + ", " + sis.size() + " segments, maxDoc " + r.maxDoc() + ", numDocs " + r.numDocs());
      for (SegmentCommitInfo s : sis) System.out.println("  " + s.info.name + " codec=" + s.info.getCodec().getName() + " docs=" + s.info.maxDoc() + " del=" + s.getDelCount() + " sort=" + s.info.getIndexSort() + " compound=" + s.info.getUseCompoundFile());
      LeafReader l = r.leaves().get(0).reader();
      for (FieldInfo f : l.getFieldInfos()) System.out.println("  field " + f.name + " index=" + f.getIndexOptions() + " dv=" + f.getDocValuesType() + " points=" + f.getPointDimensionCount() + " vec=" + f.getVectorDimension() + " attrs=" + f.attributes());
      IndexSearcher s = new IndexSearcher(r);
      Terms types = MultiTerms.getTerms(r, "type");
      if (types != null) {
        TermsEnum te = types.iterator();
        while (te.next() != null) {
          String t = te.term().utf8ToString();
          TopDocs td = s.search(new TermQuery(new Term("type", t)), 1);
          System.out.println("  type=" + t + ": " + s.count(new TermQuery(new Term("type", t))) + " docs; sample " + r.storedFields().document(td.scoreDocs[0].doc));
        }
      }
    }
  }
}

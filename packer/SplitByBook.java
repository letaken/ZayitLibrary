import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import org.apache.lucene.codecs.KnnVectorsFormat;
import org.apache.lucene.codecs.lucene104.Lucene104Codec;
import org.apache.lucene.codecs.lucene99.Lucene99HnswVectorsFormat;
import org.apache.lucene.index.*;
import org.apache.lucene.store.FSDirectory;
import org.apache.lucene.util.Bits;
import org.apache.lucene.util.FixedBitSet;

/**
 * The packer's step for Pardes' vector index (pardes.vec.lucene, one segment): rewrites it as one segment per book,
 * with the codec and HNSW settings of Pardes' VectorIndexBuilder, and keeps its commit data. The vectors are copied as
 * they are; only the HNSW graph is built again, per book. Writes books.tsv: segment name, book id, documents.
 * Usage: SplitByBook SRC OUT
 */
public class SplitByBook {
  public static void main(String[] a) throws Exception {
    Path src = Paths.get(a[0]), out = Paths.get(a[1]);
    Set<Integer> only = new HashSet<>();
    if (a.length > 2) for (String b : a[2].split(",")) only.add(Integer.parseInt(b));
    int workers = Runtime.getRuntime().availableProcessors();
    ExecutorService executor = Executors.newFixedThreadPool(workers);
    KnnVectorsFormat vectors = new Lucene99HnswVectorsFormat(16, 100, workers, executor);
    IndexWriterConfig cfg = new IndexWriterConfig();
    cfg.setOpenMode(IndexWriterConfig.OpenMode.CREATE);
    cfg.setCodec(new Lucene104Codec() {
      @Override public KnnVectorsFormat getKnnVectorsFormatForField(String field) { return vectors; }
    });
    cfg.setMergePolicy(new FilterMergePolicy(NoMergePolicy.INSTANCE) {
      @Override public boolean useCompoundFile(SegmentInfos infos, SegmentCommitInfo seg, MergeContext ctx) { return true; }
    });
    cfg.setUseCompoundFile(true);

    long t0 = System.nanoTime();
    try (DirectoryReader reader = DirectoryReader.open(FSDirectory.open(src));
         IndexWriter writer = new IndexWriter(FSDirectory.open(out), cfg);
         java.io.PrintWriter tsv = new java.io.PrintWriter(Files.newBufferedWriter(out.resolveSibling(out.getFileName() + ".books.tsv")))) {
      Map<String, String> userData = reader.getIndexCommit().getUserData();
      System.out.println("source: " + reader.leaves().size() + " segment(s), " + reader.maxDoc() + " docs, commit " + userData);
      for (LeafReaderContext leaf : reader.leaves()) {
        CodecReader codecReader = (CodecReader) leaf.reader();
        // Each document's book, from the book_id points: much faster than the stored fields
        int maxDoc = codecReader.maxDoc();
        int[] bookOf = new int[maxDoc];
        PointValues points = codecReader.getPointValues("book_id");
        points.intersect(new PointValues.IntersectVisitor() {
          int value;
          @Override public void visit(int doc) { throw new UnsupportedOperationException(); }
          @Override public void visit(int doc, byte[] packed) { bookOf[doc] = org.apache.lucene.util.NumericUtils.sortableBytesToInt(packed, 0); }
          @Override public PointValues.Relation compare(byte[] min, byte[] max) { return PointValues.Relation.CELL_CROSSES_QUERY; }
        });
        Bits live = codecReader.getLiveDocs();
        TreeMap<Integer, FixedBitSet> byBook = new TreeMap<>();
        for (int d = 0; d < maxDoc; d++) {
          if (live != null && !live.get(d)) continue;
          if (!only.isEmpty() && !only.contains(bookOf[d])) continue;
          byBook.computeIfAbsent(bookOf[d], b -> new FixedBitSet(maxDoc)).set(d);
        }
        TreeMap<Integer, Integer> counts = new TreeMap<>();
        for (int d = 0; d < maxDoc; d++) counts.merge(bookOf[d], 1, Integer::sum);
        System.out.println(counts.size() + " books in the index; splitting " + byBook.size());
        try (java.io.PrintWriter all = new java.io.PrintWriter(Files.newBufferedWriter(out.resolveSibling("vec-books-all.tsv")))) {
          for (var c : counts.entrySet()) all.println(c.getKey() + "\t" + c.getValue());
        }
        int done = 0;
        for (Map.Entry<Integer, FixedBitSet> e : byBook.entrySet()) {
          FixedBitSet docs = e.getValue();
          int count = docs.cardinality();
          writer.addIndexes(new OnlyDocs(codecReader, docs, count));
          // addIndexes commits nothing: the new segment is the writer's last one
          String name = lastSegmentName(writer);
          tsv.println(name + "\t" + e.getKey() + "\t" + count);
          if (++done % 500 == 0) System.out.printf("%d/%d books, %.0f s%n", done, byBook.size(), (System.nanoTime() - t0) / 1e9);
        }
      }
      writer.setLiveCommitData(userData.entrySet());
      writer.commit();
    }
    executor.shutdown();
    System.out.printf("done in %.0f s%n", (System.nanoTime() - t0) / 1e9);
  }

  static String lastSegmentName(IndexWriter w) throws Exception {
    // the writer's segments in order; the one addIndexes just wrote is the last
    java.lang.reflect.Field f = IndexWriter.class.getDeclaredField("segmentInfos");
    f.setAccessible(true);
    SegmentInfos infos = (SegmentInfos) f.get(w);
    return infos.info(infos.size() - 1).info.name;
  }

  /** The reader with only [docs] live: addIndexes copies only those, as zayit-subset's Builder does. */
  static final class OnlyDocs extends FilterCodecReader {
    final Bits live; final int count;
    OnlyDocs(CodecReader in, Bits live, int count) { super(in); this.live = live; this.count = count; }
    @Override public Bits getLiveDocs() { return live; }
    @Override public int numDocs() { return count; }
    @Override public CacheHelper getCoreCacheHelper() { return null; }
    @Override public CacheHelper getReaderCacheHelper() { return null; }
  }
}

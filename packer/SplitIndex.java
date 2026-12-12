import java.io.IOException;
import java.io.UncheckedIOException;
import java.io.PrintWriter;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import org.apache.lucene.codecs.KnnVectorsReader;
import org.apache.lucene.index.*;
import org.apache.lucene.search.Sort;
import org.apache.lucene.store.FSDirectory;
import org.apache.lucene.util.Bits;
import org.apache.lucene.util.FixedBitSet;

/**
 * The packer's step for Zayit's search indexes: rewrites an index as one segment per group, a group being a book
 * (seforim.db.lucene: its lines and title documents, by book_id) or, in the suggestions index (seforim.db.lookup.lucene),
 * a book (type=book) or an author (type=author, by author_id). The documents are copied as they are, without the vector
 * fields (Zayit's semantic search is not open). The index sort, if any, is kept.
 *
 * Cutting one group out of a segment costs a pass over the whole segment, so the groups are not cut one by one from
 * the full index (thousands of passes over gigabytes) but by halves: the index into two, each half into two, and so on,
 * each level one pass over the index. Writes OUT and OUT.groups.tsv (segment name, group, documents).
 *
 *     SplitIndex text|lookup SRC OUT [TMP]
 */
public class SplitIndex {
  static final ExecutorService POOL = Executors.newFixedThreadPool(Runtime.getRuntime().availableProcessors());
  static IndexWriter out;
  static final Object OUT_LOCK = new Object(); // not the writer itself: Lucene locks on it, and addIndexes waits for a merge thread that needs it
  static Path tmp;
  static final Map<String, String> names = new ConcurrentHashMap<>(); // segment -> group
  static final Map<String, Integer> sizes = new ConcurrentHashMap<>();
  static Sort sort;
  static int nextTmp = 0;

  public static void main(String[] a) throws Exception {
    boolean lookup = a[0].equals("lookup");
    Path src = Paths.get(a[1]), dst = Paths.get(a[2]);
    tmp = a.length > 3 ? Paths.get(a[3]) : dst.resolveSibling(dst.getFileName() + ".tmp");
    long t0 = System.nanoTime();
    try (DirectoryReader reader = DirectoryReader.open(FSDirectory.open(src))) {
      List<Part> parts = new ArrayList<>();
      TreeSet<String> all = new TreeSet<>(GROUP_ORDER);
      for (LeafReaderContext ctx : reader.leaves()) {
        CodecReader leaf = (CodecReader) ctx.reader();
        if (sort == null) sort = leaf.getMetaData().sort();
        String[] groupOf = groups(leaf, lookup);
        all.addAll(Arrays.asList(groupOf));
        parts.add(new Part(leaf, groupOf));
      }
      System.out.printf("%d documents in %d segment(s), %d groups, sort %s%n", reader.maxDoc(), parts.size(), all.size(), sort);
      out = writer(dst, true);
      split(parts, new ArrayList<>(all), 0).get();
      out.setLiveCommitData(reader.getIndexCommit().getUserData().entrySet());
      out.commit();
      out.close();
    }
    POOL.shutdown();
    try (PrintWriter tsv = new PrintWriter(Files.newBufferedWriter(dst.resolveSibling(dst.getFileName() + ".groups.tsv")))) {
      names.entrySet().stream().sorted(Map.Entry.comparingByValue(GROUP_ORDER))
          .forEach(e -> tsv.println(e.getKey() + "\t" + e.getValue() + "\t" + sizes.get(e.getKey())));
    }
    deleteTree(tmp);
    System.out.printf("%d segments written in %.0f s%n", names.size(), (System.nanoTime() - t0) / 1e9);
  }

  /** book:12 before book:100, books before authors. */
  static final Comparator<String> GROUP_ORDER = Comparator.comparing((String g) -> g.substring(0, g.indexOf(':')))
      .thenComparingInt(g -> Integer.parseInt(g.substring(g.indexOf(':') + 1)));

  /** Each document's group, from the doc values (book_id) or the stored fields (author_id, few documents). */
  static String[] groups(CodecReader leaf, boolean lookup) throws IOException {
    int n = leaf.maxDoc();
    String[] g = new String[n];
    NumericDocValues book = leaf.getNumericDocValues("book_id");
    for (int d = book == null ? DocIdSetIteratorEnd() : book.nextDoc(); d != org.apache.lucene.search.DocIdSetIterator.NO_MORE_DOCS; d = book.nextDoc()) g[d] = "book:" + book.longValue();
    StoredFields stored = leaf.storedFields();
    for (int d = 0; d < n; d++) {
      if (g[d] != null) continue;
      var doc = stored.document(d);
      if (lookup && doc.get("author_id") != null) g[d] = "author:" + doc.get("author_id");
      else throw new IllegalStateException("document " + d + " has no group: " + doc);
    }
    return g;
  }
  static int DocIdSetIteratorEnd() { return org.apache.lucene.search.DocIdSetIterator.NO_MORE_DOCS; }

  record Part(CodecReader reader, String[] groupOf) {}

  /** Writes [groups] (sorted) out of [parts]: one group straight into the output, more by halves through a temporary index. */
  static CompletableFuture<Void> split(List<Part> parts, List<String> groups, int depth) {
    return CompletableFuture.supplyAsync(() -> null, POOL).thenCompose(x -> {
      try {
        if (groups.size() == 1) {
          String g = groups.get(0);
          List<CodecReader> only = keep(parts, Set.of(g), depth == 0);
          if (only.isEmpty()) return CompletableFuture.completedFuture(null);
          synchronized (OUT_LOCK) { // one segment per group, and its name known: addIndexes one at a time
            out.addIndexes(only.toArray(new CodecReader[0]));
            SegmentCommitInfo last = lastSegment(out);
            names.put(last.info.name, g);
            sizes.put(last.info.name, last.info.maxDoc());
          }
          return CompletableFuture.completedFuture(null);
        }
        int mid = groups.size() / 2;
        List<String> left = groups.subList(0, mid), right = groups.subList(mid, groups.size());
        List<CompletableFuture<Void>> halves = new ArrayList<>();
        for (List<String> half : List.of(left, right)) halves.add(half(parts, half, depth));
        return CompletableFuture.allOf(halves.toArray(new CompletableFuture[0]));
      } catch (IOException e) {
        throw new CompletionException(e);
      }
    });
  }

  static CompletableFuture<Void> half(List<Part> parts, List<String> groups, int depth) throws IOException {
    if (groups.size() <= 2) return split(parts, groups, depth + 1).thenApply(x -> null);
    // a temporary index with these groups' documents only, then split it in turn
    Path dir;
    synchronized (SplitIndex.class) { dir = tmp.resolve("t" + (nextTmp++)); }
    Set<String> set = new HashSet<>(groups);
    List<CodecReader> kept = keep(parts, set, depth == 0);
    try (IndexWriter w = writer(dir, false)) {
      if (!kept.isEmpty()) w.addIndexes(kept.toArray(new CodecReader[0]));
      w.commit();
    }
    DirectoryReader r = DirectoryReader.open(FSDirectory.open(dir));
    List<Part> sub = new ArrayList<>();
    for (LeafReaderContext ctx : r.leaves()) {
      CodecReader leaf = (CodecReader) ctx.reader();
      // the parent's groups, in the child's order: carried by the documents' own fields again
      sub.add(new Part(leaf, groups(leaf, true)));
    }
    return split(sub, groups, depth + 1).whenComplete((x, e) -> {
      try { r.close(); deleteTree(dir); } catch (IOException io) { throw new UncheckedIOException(io); }
    });
  }

  /** The documents of [parts] in [groups], each part seen through them only; vectors dropped on the first cut. */
  static List<CodecReader> keep(List<Part> parts, Set<String> groups, boolean dropVectors) {
    List<CodecReader> out = new ArrayList<>();
    for (Part p : parts) {
      int n = p.reader.maxDoc();
      FixedBitSet bits = new FixedBitSet(n);
      Bits live = p.reader.getLiveDocs();
      for (int d = 0; d < n; d++) if ((live == null || live.get(d)) && groups.contains(p.groupOf[d])) bits.set(d);
      int count = bits.cardinality();
      if (count > 0) out.add(new Kept(p.reader, bits, count, dropVectors || true));
    }
    return out;
  }

  static IndexWriter writer(Path dir, boolean compound) throws IOException {
    IndexWriterConfig c = new IndexWriterConfig();
    c.setOpenMode(IndexWriterConfig.OpenMode.CREATE);
    if (sort != null) c.setIndexSort(sort);
    c.setUseCompoundFile(compound);
    c.setMergePolicy(new FilterMergePolicy(NoMergePolicy.INSTANCE) {
      @Override public boolean useCompoundFile(SegmentInfos infos, SegmentCommitInfo seg, MergeContext ctx) { return compound; }
    });
    c.setRAMBufferSizeMB(256);
    return new IndexWriter(FSDirectory.open(dir), c);
  }

  static SegmentCommitInfo lastSegment(IndexWriter w) {
    try {
      java.lang.reflect.Field f = IndexWriter.class.getDeclaredField("segmentInfos");
      f.setAccessible(true);
      SegmentInfos infos = (SegmentInfos) f.get(w);
      return infos.info(infos.size() - 1);
    } catch (ReflectiveOperationException e) {
      throw new IllegalStateException(e);
    }
  }

  static void deleteTree(Path p) throws IOException {
    if (!Files.exists(p)) return;
    try (var s = Files.walk(p)) { s.sorted(Comparator.reverseOrder()).forEach(x -> x.toFile().delete()); }
  }

  /** A segment seen through the kept documents only, without its vector fields: zayit-subset's Builder.Kept. */
  static final class Kept extends FilterCodecReader {
    final Bits live; final int count; final FieldInfos infos; final boolean dropVectors;
    Kept(CodecReader in, Bits live, int count, boolean dropVectors) {
      super(in);
      this.live = live; this.count = count; this.dropVectors = dropVectors;
      this.infos = dropVectors
          ? new FieldInfos(java.util.stream.StreamSupport.stream(in.getFieldInfos().spliterator(), false).filter(f -> f.getVectorDimension() == 0).toArray(FieldInfo[]::new))
          : in.getFieldInfos();
    }
    @Override public Bits getLiveDocs() { return live; }
    @Override public int numDocs() { return count; }
    @Override public FieldInfos getFieldInfos() { return infos; }
    @Override public KnnVectorsReader getVectorReader() { return dropVectors ? null : super.getVectorReader(); }
    @Override public CacheHelper getCoreCacheHelper() { return null; }
    @Override public CacheHelper getReaderCacheHelper() { return null; }
  }
}

package dk.itu.datasys.storage;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Predicate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;

/**
 * The storage core of the engine. Data lives under one data directory, one file per table, and every
 * partition in it is immutable: a COPY appends new partitions and a DELETE rewrites the ones that lose
 * a row into new ones, so no byte a reader may be looking at is ever overwritten.
 *
 * <p>Metadata lives in main memory while the engine runs, as one {@link TableVersions} per table.
 * A commit is one insert into that table's version map, which is why it is atomic and why a reader of
 * an older version never waits for it. The catalog file is written once, by {@link #close()}, and
 * holds the newest version of every table: it is what a restart reads, not what a commit updates.
 *
 * <p>Two writers of one table run without a lock between them. Each reserves the bytes it needs from
 * the table's tail before it writes, so the ranges they write into are disjoint, and each then races
 * for the same version number, so exactly one of them commits and the other throws a
 * {@link ConflictException}. Both points of contention are one atomic step on shared state.
 */
public final class StorageEngine implements AutoCloseable {

    private static final Logger LOGGER = LoggerFactory.getLogger(StorageEngine.class);

    /** Rows per partition unless the caller asks for another size. Tests use much smaller values. */
    static final int DEFAULT_MAX_ROWS_PER_PARTITION = 1024;

    private final Path dataDirectory;
    private final int maxRowsPerPartition;
    private final Map<String, TableVersions> tables = new ConcurrentHashMap<>();

    /** The session every line of this engine's log is tagged with, whatever thread writes it. */
    private final String sessionId;

    /** Runs before a commit's validation. Production never touches it; a test parks a writer here. */
    Runnable beforeCommit = () -> { };

    /**
     * Runs between reserving a partition's place in the data file and writing it there. Production
     * never touches it; a test parks a writer in exactly the gap where two of them would collide if
     * where to write were read from the file rather than reserved.
     */
    Runnable beforeWrite = () -> { };

    public StorageEngine(Path dataDirectory) {
        this(dataDirectory, DEFAULT_MAX_ROWS_PER_PARTITION);
    }

    public StorageEngine(Path dataDirectory, int maxRowsPerPartition) {
        this.dataDirectory = dataDirectory;
        this.maxRowsPerPartition = maxRowsPerPartition;
        try {
            Files.createDirectories(dataDirectory);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        // The front door sets the session, and an engine used without it, as in the tests, makes one
        // up. Either way the engine keeps it, because the MDC belongs to one thread and a statement
        // may run on any thread: see enterSession.
        sessionId = MDC.get("sessionId") != null ? MDC.get("sessionId") : UUID.randomUUID().toString();
        enterSession();
        // The catalog holds one version per table, the newest the last run committed, and that
        // version becomes the first key of this run's map. Older versions do not survive a restart.
        for (Catalog.Table table : Catalog.load(dataDirectory).tables()) {
            tables.put(table.name(), new TableVersions(table.name(), table.columns(), table.version(),
                    table.partitions(), openDataFile(table.name())));
        }
    }

    /**
     * Tags the calling thread with this engine's session if it carries none. The MDC is thread-local
     * and a writer may run on a thread the front door never touched, which would leave that thread's
     * log lines with an empty session and an empty statement number. The log is read back as CSV with
     * one column per field, so an empty statement number is not a gap in a line, it is a line the
     * engine can no longer parse, and one such line makes the whole log unreadable to its own COPY.
     */
    private void enterSession() {
        if (MDC.get("sessionId") == null) {
            MDC.put("sessionId", sessionId);
            // The number of a statement that belongs to no statement, as the start and stop lines use
            MDC.put("statementNumber", "0");
        }
    }

    /** Creates an empty table, which is version 0: a schema, a data file, and no partitions. */
    public void createTable(String tableName, List<ColumnSpec> columns) {
        long startNanos = System.nanoTime();
        enterSession();
        requireValidSchema(tableName, columns);
        TableVersions table =
                new TableVersions(tableName, columns, 0, List.of(), openDataFile(tableName));
        // putIfAbsent rather than a lookup and an insert: two statements creating the same table race
        // over one key, and exactly one of them finds it free
        if (tables.putIfAbsent(tableName, table) != null) {
            throw new IllegalArgumentException("table already exists: " + tableName);
        }
        LOGGER.debug("table={} columns={} version=0 durationMs={}",
                tableName, columns.size(), millisSince(startNanos));
    }

    /**
     * Appends the rows of a CSV file to a table as new partitions and commits them as the next
     * version. A table takes any number of COPY statements; each one adds to what is already there.
     */
    public CopyStats copyFile(String tableName, String csvFilePath) {
        long startNanos = System.nanoTime();
        enterSession();
        TableVersions table = requireTable(tableName);
        Snapshot snapshot = table.snapshot();
        Path csvPath = Path.of(csvFilePath);
        List<Object[]> rows = CsvReader.readRows(csvPath, table.columns());

        List<Catalog.Partition> added = appendPartitions(table, chunk(rows, maxRowsPerPartition));
        List<Catalog.Partition> committed = new ArrayList<>(snapshot.partitions);
        committed.addAll(added);
        int version = commit(table, snapshot, committed);

        LOGGER.debug("table={} file={} rows={} partitions={} version={} durationMs={}", tableName,
                csvPath.getFileName(), rows.size(), added.size(), version, millisSince(startNanos));
        return new CopyStats(version, rows.size(), added.size());
    }

    /**
     * Deletes every row of the snapshot that the row test accepts, without modifying a partition.
     * The rewrite set is the planner's decision, handed in: the partitions whose summaries say they
     * may hold a match. Each of them is read, its surviving rows are appended as a new partition, and
     * the new partition list takes its place. A partition outside the set, and one inside it that
     * turns out to hold no match, is carried over by reference with the offset it already had.
     *
     * <p>The commit is the last step and it is one insert. Anything that stops the statement before
     * it, a crash or a conflict, leaves the rows this delete wrote in the data file with nothing
     * pointing at them: invisible, and wasted space.
     */
    public DeleteStats delete(Snapshot snapshot, List<Integer> rewriteSet, Predicate<Object[]> matches) {
        long startNanos = System.nanoTime();
        enterSession();
        TableVersions table = requireTable(snapshot.tableName());

        // The rows that survive, for every partition that loses at least one. Sorted by partition
        // number, so that the rewritten partitions come back in the order they are put back.
        NavigableMap<Integer, List<Object[]>> survivors = new TreeMap<>();
        int rowsDeleted = 0;
        for (int number : rewriteSet) {
            Catalog.Partition partition = snapshot.partitions.get(number);
            List<Object[]> kept = new ArrayList<>();
            for (Object[] row : readPartition(table, partition)) {
                if (!matches.test(row)) {
                    kept.add(row);
                }
            }
            if (kept.size() < partition.rowCount()) {
                rowsDeleted += partition.rowCount() - kept.size();
                survivors.put(number, kept);
            }
        }
        if (survivors.isEmpty()) {
            // Nothing was rewritten, so there is nothing to commit and the table stays at its version
            LOGGER.debug("table={} rowsDeleted=0 partitionsRewritten=0 version={} durationMs={}",
                    snapshot.tableName(), snapshot.version(), millisSince(startNanos));
            return new DeleteStats(snapshot.version(), 0, 0, snapshot.partitionCount());
        }

        // A partition all of whose rows matched leaves no successor, so it is written as no partition
        Iterator<Catalog.Partition> written = appendPartitions(table,
                survivors.values().stream().filter(rows -> !rows.isEmpty()).toList()).iterator();
        List<Catalog.Partition> committed = new ArrayList<>();
        for (int number = 0; number < snapshot.partitionCount(); number++) {
            if (!survivors.containsKey(number)) {
                committed.add(snapshot.partitions.get(number));
            } else if (!survivors.get(number).isEmpty()) {
                committed.add(written.next());
            }
        }
        int version = commit(table, snapshot, committed);

        LOGGER.debug("table={} rowsDeleted={} partitionsRewritten={} version={} durationMs={}",
                snapshot.tableName(), rowsDeleted, survivors.size(), version, millisSince(startNanos));
        return new DeleteStats(version, rowsDeleted, survivors.size(),
                snapshot.partitionCount() - survivors.size());
    }

    /**
     * The newest committed version of a table, pinned. A statement takes one of these when it starts
     * and reads everything else through it, so a version committed while it runs stays invisible to it.
     */
    public Snapshot snapshot(String tableName) {
        return requireTable(tableName).snapshot();
    }

    /** The table's schema, in column order. Throws IllegalArgumentException if unknown. */
    public List<ColumnSpec> schema(String tableName) {
        return requireTable(tableName).columns();
    }

    /**
     * The range of one column in every partition of the snapshot, in partition order. This is what the
     * planner prunes with, and reading it costs nothing but a look at metadata already in memory.
     */
    public List<ColumnRange> columnRanges(Snapshot snapshot, String columnName) {
        TableVersions table = requireTable(snapshot.tableName());
        int columnIndex = requireColumn(table.columns(), columnName);
        ColumnType type = table.columns().get(columnIndex).type();
        List<ColumnRange> ranges = new ArrayList<>();
        for (Catalog.Partition partition : snapshot.partitions) {
            Catalog.Summary summary = partition.summaries().get(columnIndex);
            ranges.add(new ColumnRange(Values.parse(type, summary.min()), Values.parse(type, summary.max())));
        }
        return ranges;
    }

    /**
     * What the planner estimates one table with: the rows of the partitions it will read, and the
     * distinct values of every column in them. The partitions are the ones that survived pruning, so
     * the statistics describe what the statement reads rather than what the table holds, and the
     * per-partition NDVs are merged by the rule {@link TableStats#mergeNdv} records.
     */
    public TableStats statistics(Snapshot snapshot, List<Integer> partitionNumbers) {
        List<ColumnSpec> columns = requireTable(snapshot.tableName()).columns();
        Map<String, Long> ndvByColumn = new LinkedHashMap<>();
        long rows = 0;
        for (int number : partitionNumbers) {
            Catalog.Partition partition = snapshot.partitions.get(number);
            rows += partition.rowCount();
            for (int i = 0; i < columns.size(); i++) {
                ndvByColumn.merge(columns.get(i).name(), partition.summaries().get(i).ndv(),
                        TableStats::mergeNdv);
            }
        }
        return new TableStats(rows, ndvByColumn);
    }

    /** The rows of one partition of the snapshot, in the order they were written. */
    public List<Object[]> readPartition(Snapshot snapshot, int partitionNumber) {
        return readPartition(requireTable(snapshot.tableName()), snapshot.partitions.get(partitionNumber));
    }

    /**
     * Writes the newest version of every table to the catalog file. This is the engine's only write of
     * metadata: everything before it happened in main memory. Nothing is running by the time a session
     * closes, so the versions a reader might still have pinned need not be written with it.
     */
    @Override
    public void close() {
        enterSession();
        List<Catalog.Table> newest = new ArrayList<>();
        for (TableVersions table : tables.values()) {
            newest.add(table.newest());
        }
        // By name, so that the file is the same for the same content and reads as a diff, not a shuffle
        newest.sort(Comparator.comparing(Catalog.Table::name));
        new Catalog(newest).save(dataDirectory);
        LOGGER.debug("catalog saved tables={}", newest.size());
    }

    /**
     * A schema the engine would accept: at least one column and no repeated names. Public and static
     * so that the SQL binder can apply the same rule before a statement ever reaches the engine.
     */
    public static void requireValidSchema(String tableName, List<ColumnSpec> columns) {
        if (columns.isEmpty()) {
            throw new IllegalArgumentException("table needs at least one column: " + tableName);
        }
        Set<String> names = new HashSet<>();
        for (ColumnSpec column : columns) {
            if (!names.add(column.name())) {
                throw new IllegalArgumentException("duplicate column name: " + column.name());
            }
        }
    }

    /** The position of a column in a schema. Throws IllegalArgumentException if it is not there. */
    public static int requireColumn(List<ColumnSpec> columns, String columnName) {
        for (int i = 0; i < columns.size(); i++) {
            if (columns.get(i).name().equals(columnName)) {
                return i;
            }
        }
        throw new IllegalArgumentException("unknown column: " + columnName);
    }

    /** Rejects a constant whose Java type is not the one the column's type demands. */
    public static void requireConstantType(ColumnSpec column, Object constant) {
        Class<?> expected = Values.javaType(column.type());
        if (constant == null || !expected.equals(constant.getClass())) {
            throw new IllegalArgumentException("column " + column.name() + " of type " + column.type()
                    + " needs a constant of type " + expected.getSimpleName());
        }
    }

    /** Splits rows into the groups of at most maxRows that a COPY writes as one partition each. */
    static List<List<Object[]>> chunk(List<Object[]> rows, int maxRows) {
        List<List<Object[]>> groups = new ArrayList<>();
        for (int start = 0; start < rows.size(); start += maxRows) {
            groups.add(rows.subList(start, Math.min(start + maxRows, rows.size())));
        }
        return groups;
    }

    /**
     * The step both writers end at: the hook a test parks a writer in, and then the one atomic insert
     * that makes the partitions visible. Everything before it wrote bytes that nobody can reach, which
     * is why a writer that loses here has published nothing.
     */
    private int commit(TableVersions table, Snapshot snapshot, List<Catalog.Partition> partitions) {
        beforeCommit.run();
        return table.commit(snapshot.version(), partitions);
    }

    /**
     * Appends each group of rows to the table's data file as one partition, and summarizes it. Both
     * writers go through here: a COPY hands in the chunks of a CSV file, a DELETE the surviving rows
     * of the partitions it rewrites.
     *
     * <p>A partition is serialized into memory first and its place in the file is then reserved, so
     * where it lands is decided by one atomic step rather than by the size the file happened to have.
     * Two writers therefore own disjoint ranges and write into them by offset, and neither can move
     * the other's partitions. Appending is what keeps every partition already in the file untouched,
     * at the price of a file that grows past the rows it still holds.
     */
    private List<Catalog.Partition> appendPartitions(TableVersions table, List<List<Object[]>> groups) {
        if (groups.isEmpty()) {
            return List.of();
        }
        List<Catalog.Partition> partitions = new ArrayList<>();
        try (FileChannel channel = FileChannel.open(dataFile(table.name()), StandardOpenOption.WRITE)) {
            for (List<Object[]> rows : groups) {
                byte[] bytes = serialize(table.columns(), rows);
                long offset = table.reserve(bytes.length);
                beforeWrite.run();
                writeAt(channel, offset, bytes);
                partitions.add(new Catalog.Partition(offset, rows.size(), summarize(table, rows, offset)));
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return partitions;
    }

    /** One partition's rows in the data file's format, ready to be placed at the offset it reserves. */
    private static byte[] serialize(List<ColumnSpec> columns, List<Object[]> rows) throws IOException {
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(buffer);
        for (Object[] row : rows) {
            DataFile.writeRow(out, columns, row);
        }
        return buffer.toByteArray();
    }

    /**
     * Writes bytes at an absolute offset. A positional write ignores the channel's own position, so it
     * puts the bytes where they were reserved no matter what another writer is doing to the same file.
     */
    private static void writeAt(FileChannel channel, long offset, byte[] bytes) throws IOException {
        ByteBuffer remaining = ByteBuffer.wrap(bytes);
        while (remaining.hasRemaining()) {
            channel.write(remaining, offset + remaining.position());
        }
    }

    /**
     * Creates the table's data file with its header if it is not there yet, and returns the offset the
     * next partition starts at, which is the size the file has now. Writing the header when the engine
     * first learns of a table is what leaves every append a plain write into reserved space, with no
     * first-writer special case that two writers would have to agree on.
     */
    private long openDataFile(String tableName) {
        Path file = dataFile(tableName);
        try {
            if (!Files.exists(file)) {
                try (DataOutputStream out = new DataOutputStream(Files.newOutputStream(file))) {
                    DataFile.writeHeader(out);
                }
            }
            return Files.size(file);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * The min, the max, and the number of distinct values of every column of one partition, logged
     * as they are created. A partition is named by its offset here rather than by a number, because
     * its number is a position in one version's list and the partition outlives that version.
     */
    private List<Catalog.Summary> summarize(TableVersions table, List<Object[]> rows, long offset) {
        List<Catalog.Summary> summaries = new ArrayList<>();
        for (int i = 0; i < table.columns().size(); i++) {
            ColumnSpec column = table.columns().get(i);
            List<Object> values = new ArrayList<>();
            for (Object[] row : rows) {
                values.add(row[i]);
            }
            Catalog.Summary summary = Values.summarize(column.type(), values);
            LOGGER.debug("table={} offset={} column={} min={} max={} rows={} ndv={}", table.name(),
                    offset, column.name(), summary.min(), summary.max(), rows.size(), summary.ndv());
            summaries.add(summary);
        }
        return summaries;
    }

    private List<Object[]> readPartition(TableVersions table, Catalog.Partition partition) {
        List<Object[]> rows = new ArrayList<>();
        try (RandomAccessFile file = new RandomAccessFile(dataFile(table.name()).toFile(), "r")) {
            DataFile.readHeader(file);
            file.seek(partition.offset());
            for (int i = 0; i < partition.rowCount(); i++) {
                rows.add(DataFile.readRow(file, table.columns()));
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return rows;
    }

    private Path dataFile(String tableName) {
        return dataDirectory.resolve(tableName + ".dat");
    }

    private TableVersions requireTable(String tableName) {
        TableVersions table = tables.get(tableName);
        if (table == null) {
            throw new IllegalArgumentException("unknown table: " + tableName);
        }
        return table;
    }

    private static long millisSince(long startNanos) {
        return (System.nanoTime() - startNanos) / 1_000_000;
    }
}

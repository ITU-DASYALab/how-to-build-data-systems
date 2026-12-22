package dk.itu.datasys.storage;

import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Everything one table owns while the engine runs: every committed version, as a map from version
 * number to the partition list that version made visible, and the tail of its data file, which is the
 * offset the next partition written will start at. A schema belongs to the table and never changes; a
 * partition list belongs to a version and is immutable once committed, so a reader that holds one can
 * be given no reason to look again.
 *
 * <p>Both pieces of shared state move by a single atomic step, and that is the whole of the
 * concurrency design. A commit is one {@code putIfAbsent} of the key {@code base + 1}: it either wins
 * the key or finds it taken, and that is what makes a version appear as a whole or not at all. A
 * reservation is one {@code getAndAdd} on the tail: it hands the caller a run of bytes that no other
 * writer can be handed. Readers are never blocked by either, because no key is ever replaced or
 * removed and no byte a reader may be looking at is ever reserved twice.
 */
final class TableVersions {

    private static final Logger LOGGER = LoggerFactory.getLogger(TableVersions.class);

    private final String name;
    private final List<ColumnSpec> columns;
    private final ConcurrentHashMap<Integer, List<Catalog.Partition>> partitionsByVersion =
            new ConcurrentHashMap<>();
    private final AtomicLong tail;

    /**
     * A table at its first version: 0 with no partitions for CREATE TABLE, or what the catalog held.
     * The tail starts at the end of the data file as it is now, so that an append lands behind every
     * byte already in it, including bytes this run has no version pointing at.
     */
    TableVersions(String name, List<ColumnSpec> columns, int version,
            List<Catalog.Partition> partitions, long tail) {
        this.name = name;
        this.columns = List.copyOf(columns);
        this.tail = new AtomicLong(tail);
        partitionsByVersion.put(version, List.copyOf(partitions));
    }

    String name() {
        return name;
    }

    List<ColumnSpec> columns() {
        return columns;
    }

    /** The highest committed version, which is what a statement pins when it starts. */
    int latestVersion() {
        return partitionsByVersion.keySet().stream().mapToInt(Integer::intValue).max().orElseThrow();
    }

    /**
     * The newest committed version and its partitions. A commit that lands between the two reads below
     * cannot corrupt the result: the key that was highest is still there, with the list it was
     * committed with, so the snapshot is a version that existed rather than a mixture of two.
     */
    Snapshot snapshot() {
        int version = latestVersion();
        return new Snapshot(name, version, partitionsByVersion.get(version));
    }

    /**
     * Reserves the next run of bytes in the data file and returns the offset it starts at. Two writers
     * reserving at the same time are handed ranges that do not overlap, so each writes into its own by
     * offset: neither has to exclude the other, and neither can move where the other's partitions are.
     */
    long reserve(int bytes) {
        return tail.getAndAdd(bytes);
    }

    /**
     * Commits partitions as the successor of base and returns the new version number. The insert is
     * the commit: until it returns, nothing points at the partitions the caller wrote. Version numbers
     * are dense, so a taken {@code base + 1} means exactly one thing, that the table moved while this
     * statement worked, and the statement that moved it committed first and keeps its version.
     */
    int commit(int base, List<Catalog.Partition> partitions) {
        int version = base + 1;
        if (partitionsByVersion.putIfAbsent(version, List.copyOf(partitions)) != null) {
            int current = latestVersion();
            LOGGER.error("conflict table={} base={} current={}", name, base, current);
            throw new ConflictException(name, base, current);
        }
        return version;
    }

    /** What the catalog file records for this table: its newest version and that version's partitions. */
    Catalog.Table newest() {
        Snapshot snapshot = snapshot();
        return new Catalog.Table(name, columns, snapshot.version(), snapshot.partitions);
    }
}

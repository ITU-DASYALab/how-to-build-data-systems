package dk.itu.datasys.storage;

import java.util.List;

/**
 * One table's partition list at one committed version. A statement pins a snapshot when it starts and
 * reads no metadata again: the partitions it holds, with their offsets and row counts, are the ones it
 * will read even if another statement commits a newer version while it runs. That is what makes a
 * commit invisible to a running select and a delete's rewrite set stable from planning to commit.
 *
 * <p>Outside the storage package a snapshot is an opaque handle: it says which table and which
 * version, and everything else about it is asked of the engine that produced it.
 */
public final class Snapshot {

    private final String tableName;
    private final int version;

    /** The pinned list, immutable and package-private. Only the storage engine reads inside it. */
    final List<Catalog.Partition> partitions;

    Snapshot(String tableName, int version, List<Catalog.Partition> partitions) {
        this.tableName = tableName;
        this.version = version;
        this.partitions = partitions;
    }

    public String tableName() {
        return tableName;
    }

    /** The version this statement reads. Every summary log line records it. */
    public int version() {
        return version;
    }

    public int partitionCount() {
        return partitions.size();
    }

    @Override
    public String toString() {
        return "Snapshot[table=" + tableName + " version=" + version
                + " partitions=" + partitions.size() + "]";
    }
}

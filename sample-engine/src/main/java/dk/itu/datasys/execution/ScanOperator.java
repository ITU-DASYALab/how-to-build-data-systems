package dk.itu.datasys.execution;

import dk.itu.datasys.storage.Snapshot;
import dk.itu.datasys.storage.StorageEngine;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Reads the partitions it was handed, in order, and returns every row in them. It never sees the
 * predicate: whether a partition is worth reading is a question about min and max summaries that the
 * planner has already answered, so the scan is left as a plain reader. Handed an empty list, as a
 * fully pruned query leaves it, it reads no file at all.
 *
 * <p>The partitions are numbers in the snapshot the scan carries, not in whatever the engine holds by
 * the time the rows are pulled. A commit during a scan therefore changes nothing about what it reads.
 */
public final class ScanOperator implements Operator {

    private static final Logger LOGGER = LoggerFactory.getLogger(ScanOperator.class);

    private final StorageEngine engine;
    private final Snapshot snapshot;
    private final List<Integer> partitionNumbers;

    private int nextPartition;
    private Iterator<Object[]> rows = Collections.emptyIterator();
    private int rowsOut;

    public ScanOperator(StorageEngine engine, Snapshot snapshot, List<Integer> partitionNumbers) {
        this.engine = engine;
        this.snapshot = snapshot;
        this.partitionNumbers = List.copyOf(partitionNumbers);
    }

    @Override
    public void open() {
        nextPartition = 0;
        rows = Collections.emptyIterator();
        rowsOut = 0;
    }

    /** Reads one partition at a time, moving on when its rows run out. */
    @Override
    public Object[] next() {
        while (!rows.hasNext()) {
            if (nextPartition == partitionNumbers.size()) {
                return null;
            }
            rows = engine.readPartition(snapshot, partitionNumbers.get(nextPartition++)).iterator();
        }
        rowsOut++;
        return rows.next();
    }

    @Override
    public void close() {
        rows = Collections.emptyIterator();
        LOGGER.debug("table={} version={} partitions={} rowsOut={}", snapshot.tableName(),
                snapshot.version(), partitionNumbers.size(), rowsOut);
    }
}

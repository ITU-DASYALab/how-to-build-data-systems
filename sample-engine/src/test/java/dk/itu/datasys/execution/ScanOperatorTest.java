package dk.itu.datasys.execution;

import static org.junit.jupiter.api.Assertions.assertEquals;

import dk.itu.datasys.TestTables;
import dk.itu.datasys.storage.Snapshot;
import dk.itu.datasys.storage.StorageEngine;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Two rows per partition, so trips_sorted.csv arrives as the four partitions 12/31, 88/95, 140/187, 210/299. */
class ScanOperatorTest {

    @Test
    void returnsExactlyTheRowsOfThePartitionsItWasHanded(@TempDir Path directory) {
        StorageEngine engine = TestTables.loaded(directory, "trips_sorted.csv", 2);

        assertEquals(List.of(12L, 31L), distances(engine, List.of(0)));
        assertEquals(List.of(210L, 299L), distances(engine, List.of(3)));
        assertEquals(List.of(12L, 31L, 210L, 299L), distances(engine, List.of(0, 3)));
    }

    @Test
    void readsNothingWhenEveryPartitionWasPruned(@TempDir Path directory) {
        StorageEngine engine = TestTables.loaded(directory, "trips_sorted.csv", 2);

        assertEquals(List.of(), distances(engine, List.of()));
    }

    /**
     * A scan carries the partitions of the version it pinned, offsets and counts, not a way of asking
     * the catalog again, so a delete that commits while it is open changes nothing about the rows it
     * returns. It takes no threads to show: the delete runs between the open and the first row.
     */
    @Test
    void returnsThePinnedVersionsRowsThoughADeleteCommittedMeanwhile(@TempDir Path directory) {
        StorageEngine engine = TestTables.loaded(directory, "trips_sorted.csv", 2);
        Snapshot pinned = engine.snapshot("trips");
        ScanOperator scan = new ScanOperator(engine, pinned, List.of(0, 1, 2, 3));
        scan.open();

        engine.delete(engine.snapshot("trips"), List.of(3), row -> (Long) row[1] > 250L);

        List<Object> read = new ArrayList<>();
        for (Object[] row = scan.next(); row != null; row = scan.next()) {
            read.add(row[1]);
        }
        scan.close();
        assertEquals(List.of(12L, 31L, 88L, 95L, 140L, 187L, 210L, 299L), read,
                "299 is deleted and still readable, because the partition holding it was not modified");
        assertEquals(2, engine.snapshot("trips").version());
    }

    private static List<Object> distances(StorageEngine engine, List<Integer> partitionNumbers) {
        return new ScanOperator(engine, engine.snapshot("trips"), partitionNumbers)
                .rows().stream().map(row -> row[1]).toList();
    }
}

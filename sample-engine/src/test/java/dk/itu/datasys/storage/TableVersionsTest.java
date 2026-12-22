package dk.itu.datasys.storage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.List;
import org.junit.jupiter.api.Test;

class TableVersionsTest {

    private static final List<ColumnSpec> COLUMNS = List.of(new ColumnSpec("city", ColumnType.STRING));
    private static final Catalog.Partition FIRST =
            new Catalog.Partition(8, 2, List.of(new Catalog.Summary("Aarhus", "Copenhagen", 2)));
    private static final Catalog.Partition SECOND =
            new Catalog.Partition(40, 1, List.of(new Catalog.Summary("Odense", "Odense", 1)));

    /** A table whose data file holds nothing but its eight-byte header. */
    private static TableVersions emptyTrips() {
        return new TableVersions("trips", COLUMNS, 0, List.of(), 8);
    }

    @Test
    void startsAtTheVersionItWasCreatedWith() {
        TableVersions table = emptyTrips();

        assertEquals(0, table.latestVersion());
        assertEquals(0, table.snapshot().partitionCount());
        assertEquals("trips", table.snapshot().tableName());
    }

    @Test
    void makesEveryCommitTheNextVersion() {
        TableVersions table = emptyTrips();

        assertEquals(1, table.commit(0, List.of(FIRST)));
        assertEquals(2, table.commit(1, List.of(FIRST, SECOND)));
        assertEquals(2, table.latestVersion());
        assertEquals(2, table.snapshot().partitionCount());
    }

    /** Two commits from the same base race over one key, and the second one finds it taken. */
    @Test
    void refusesASecondCommitOnTheSameBase() {
        TableVersions table = emptyTrips();
        table.commit(0, List.of(FIRST));

        ConflictException conflict =
                assertThrows(ConflictException.class, () -> table.commit(0, List.of(SECOND)));
        assertEquals("conflict on table trips: started from version 0 but version 1 is already committed",
                conflict.getMessage());
    }

    /** Every reservation starts where the last one ended, so no two writers are given the same byte. */
    @Test
    void handsOutEveryRunOfBytesExactlyOnce() {
        TableVersions table = emptyTrips();

        assertEquals(8, table.reserve(32));
        assertEquals(40, table.reserve(16));
        assertEquals(56, table.reserve(0));
        assertEquals(56, table.reserve(4));
    }

    @Test
    void keepsEveryOlderVersionReadable() {
        TableVersions table = emptyTrips();
        Snapshot empty = table.snapshot();
        table.commit(0, List.of(FIRST));

        assertEquals(0, empty.version());
        assertEquals(0, empty.partitionCount());
        assertEquals(1, table.snapshot().version());
    }

    @Test
    void writesItsNewestVersionToTheCatalog() {
        TableVersions table = emptyTrips();
        table.commit(0, List.of(FIRST));

        assertEquals(new Catalog.Table("trips", COLUMNS, 1, List.of(FIRST)), table.newest());
    }
}

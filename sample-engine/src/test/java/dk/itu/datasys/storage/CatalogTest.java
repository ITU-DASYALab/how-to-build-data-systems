package dk.itu.datasys.storage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class CatalogTest {

    @Test
    void startsEmptyInADirectoryWithoutACatalogFile(@TempDir Path directory) {
        assertTrue(Catalog.load(directory).tables().isEmpty());
    }

    @Test
    void survivesBeingWrittenAndReadBack(@TempDir Path directory) {
        Catalog written = new Catalog(new ArrayList<>());
        written.tables().add(new Catalog.Table("trips",
                List.of(new ColumnSpec("city", ColumnType.STRING), new ColumnSpec("distance", ColumnType.LONG)),
                3, new ArrayList<>(List.of(new Catalog.Partition(8, 2,
                        List.of(new Catalog.Summary("Aarhus", "Copenhagen", 2), new Catalog.Summary("12", "187", 2)))))));
        written.save(directory);

        Catalog read = Catalog.load(directory);
        Catalog.Table trips = read.tables().getFirst();
        assertEquals(written, read);
        assertEquals(3, trips.version());
        assertEquals(ColumnType.LONG, trips.columns().get(1).type());
        assertEquals("187", trips.partitions().getFirst().summaries().get(1).max());
    }

    /** A Part 1 catalog has no version field, and its tables come back at version 0. */
    @Test
    void readsATableWrittenBeforeVersionsExisted(@TempDir Path directory) throws IOException {
        Files.writeString(directory.resolve(Catalog.FILE_NAME), """
                {"tables":[{"name":"trips","columns":[{"name":"city","type":"STRING"}],
                 "partitions":[{"offset":8,"rowCount":2,"summaries":[{"min":"Aarhus","max":"Odense"}]}]}]}""");

        Catalog.Table trips = Catalog.load(directory).tables().getFirst();

        assertEquals(0, trips.version());
        assertEquals(1, trips.partitions().size());
    }

    /**
     * Rolling forward: a partition written before NDV existed reads back as ndv=0, which no collected
     * count can be, so the absence of the statistic stays distinguishable from a value.
     */
    @Test
    void readsAPartitionWrittenBeforeNdvExisted(@TempDir Path directory) throws IOException {
        Files.writeString(directory.resolve(Catalog.FILE_NAME), """
                {"tables":[{"name":"trips","columns":[{"name":"city","type":"STRING"}],"version":1,
                 "partitions":[{"offset":8,"rowCount":2,"summaries":[{"min":"Aarhus","max":"Odense"}]}]}]}""");

        Catalog.Table trips = Catalog.load(directory).tables().getFirst();

        assertEquals(0, trips.partitions().getFirst().summaries().getFirst().ndv());
    }

    /**
     * A catalog written by a later release carries fields this one has never heard of, and they are
     * ignored rather than refused, so what a rollback onto this release loses is a statistic and not
     * a table. Jackson gives that by default, and this test is what pins it: v0.10 reads the ndv of
     * this release only because the same default was in force when it shipped, so a library upgrade
     * that turns it around should fail here rather than during a rollback.
     */
    @Test
    void readsACatalogWithFieldsItDoesNotKnow(@TempDir Path directory) throws IOException {
        Files.writeString(directory.resolve(Catalog.FILE_NAME), """
                {"tables":[{"name":"trips","columns":[{"name":"city","type":"STRING"}],"version":1,
                 "partitions":[{"offset":8,"rowCount":2,"histogram":[1,2],
                 "summaries":[{"min":"Aarhus","max":"Odense","ndv":2,"nulls":0}]}]}]}""");

        Catalog.Table trips = Catalog.load(directory).tables().getFirst();

        assertEquals(new Catalog.Summary("Aarhus", "Odense", 2),
                trips.partitions().getFirst().summaries().getFirst());
    }

    @Test
    void writesItsFileIntoTheDataDirectory(@TempDir Path directory) {
        new Catalog(new ArrayList<>()).save(directory);
        assertTrue(Files.exists(directory.resolve("catalog.json")));
    }
}

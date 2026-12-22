package dk.itu.datasys.storage;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class CsvReaderTest {

    private static final List<ColumnSpec> TRIPS = List.of(
            new ColumnSpec("city", ColumnType.STRING),
            new ColumnSpec("distance", ColumnType.LONG),
            new ColumnSpec("price", ColumnType.DOUBLE));

    @Test
    void parsesAWellFormedLineByPosition() {
        Object[] row = CsvReader.parseLine("Copenhagen,12,23.5", TRIPS, "trips.csv", 1);
        assertArrayEquals(new Object[] {"Copenhagen", 12L, 23.5}, row);
    }

    @Test
    void rejectsAMalformedValueNamingFileAndLine() {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> CsvReader.parseLine("Copenhagen,twelve,23.5", TRIPS, "trips.csv", 4));
        assertTrue(e.getMessage().contains("trips.csv"), e.getMessage());
        assertTrue(e.getMessage().contains("line 4"), e.getMessage());
        assertTrue(e.getMessage().contains("distance"), e.getMessage());
    }

    @Test
    void rejectsAWrongFieldCountNamingFileAndLine() {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> CsvReader.parseLine("Copenhagen,12", TRIPS, "trips.csv", 7));
        assertTrue(e.getMessage().contains("trips.csv"), e.getMessage());
        assertTrue(e.getMessage().contains("line 7"), e.getMessage());
    }

    @Test
    void readsEveryLineOfAFileAsData(@TempDir Path directory) throws IOException {
        Path csv = directory.resolve("two.csv");
        Files.writeString(csv, "Copenhagen,12,23.5\nAarhus,187,301.0\n");
        List<Object[]> rows = CsvReader.readRows(csv, TRIPS);
        assertEquals(2, rows.size());
        assertArrayEquals(new Object[] {"Aarhus", 187L, 301.0}, rows.get(1));
    }

    @Test
    void countsLinesFromOneWhenReportingAFaultyFile(@TempDir Path directory) throws IOException {
        Path csv = directory.resolve("broken.csv");
        Files.writeString(csv, "Copenhagen,12,23.5\nAarhus,187,cheap\n");
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> CsvReader.readRows(csv, TRIPS));
        assertTrue(e.getMessage().contains("broken.csv line 2"), e.getMessage());
    }
}

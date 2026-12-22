package dk.itu.datasys.storage;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;

class DataFileTest {

    private static final List<ColumnSpec> TRIPS = List.of(
            new ColumnSpec("city", ColumnType.STRING),
            new ColumnSpec("distance", ColumnType.LONG),
            new ColumnSpec("price", ColumnType.DOUBLE));

    @Test
    void encodesAndDecodesStrings() throws IOException {
        assertEquals("Copenhagen", roundTrip(ColumnType.STRING, "Copenhagen"));
        assertEquals("", roundTrip(ColumnType.STRING, ""));
    }

    @Test
    void encodesAndDecodesLongs() throws IOException {
        assertEquals(187L, roundTrip(ColumnType.LONG, 187L));
        assertEquals(-1L, roundTrip(ColumnType.LONG, -1L));
        assertEquals(Long.MIN_VALUE, roundTrip(ColumnType.LONG, Long.MIN_VALUE));
        assertEquals(Long.MAX_VALUE, roundTrip(ColumnType.LONG, Long.MAX_VALUE));
    }

    @Test
    void encodesAndDecodesDoubles() throws IOException {
        assertEquals(23.5, roundTrip(ColumnType.DOUBLE, 23.5));
        assertEquals(-450.25, roundTrip(ColumnType.DOUBLE, -450.25));
        assertEquals(Double.MAX_VALUE, roundTrip(ColumnType.DOUBLE, Double.MAX_VALUE));
    }

    @Test
    void encodesAndDecodesAWholeRow() throws IOException {
        Object[] row = {"Copenhagen", 12L, 23.5};
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        DataFile.writeRow(new DataOutputStream(bytes), TRIPS, row);
        assertArrayEquals(row, DataFile.readRow(input(bytes), TRIPS));
    }

    @Test
    void readsBackTheHeaderItWrote() throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        DataFile.writeHeader(new DataOutputStream(bytes));
        DataFile.readHeader(input(bytes));
    }

    @Test
    void refusesAFileThatIsNotOurs() {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        bytes.writeBytes("PAR1____".getBytes(StandardCharsets.US_ASCII));
        assertThrows(IllegalStateException.class, () -> DataFile.readHeader(input(bytes)));
    }

    private static Object roundTrip(ColumnType type, Object value) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        DataFile.writeValue(new DataOutputStream(bytes), type, value);
        return DataFile.readValue(input(bytes), type);
    }

    private static DataInputStream input(ByteArrayOutputStream bytes) {
        return new DataInputStream(new ByteArrayInputStream(bytes.toByteArray()));
    }
}

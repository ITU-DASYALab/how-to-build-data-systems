package dk.itu.datasys.storage;

import java.io.DataInput;
import java.io.DataOutput;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * The binary format of a table's data file: an eight-byte header, then the rows of every partition
 * back to back, each row holding its values in schema order.
 *
 * <p>A value is encoded as an 8-byte two's-complement long (LONG), an 8-byte IEEE 754 double
 * (DOUBLE), or a 4-byte length followed by that many ASCII bytes (STRING). {@link DataInput} and
 * {@link DataOutput} are big-endian by contract, which is the byte order this format documents.
 * Where a partition starts is recorded in the catalog, so a reader seeks straight to it.
 */
final class DataFile {

    /** Marks a file as ours, so that reading something else fails loudly instead of silently. */
    static final String MAGIC = "DSYS";

    /** Version of the layout below. A reader refuses a file it was not written for. */
    static final int VERSION = 1;

    private DataFile() { }

    static void writeHeader(DataOutput out) throws IOException {
        out.write(MAGIC.getBytes(StandardCharsets.US_ASCII));
        out.writeInt(VERSION);
    }

    static void readHeader(DataInput in) throws IOException {
        byte[] magic = new byte[MAGIC.length()];
        in.readFully(magic);
        String found = new String(magic, StandardCharsets.US_ASCII);
        if (!MAGIC.equals(found)) {
            throw new IllegalStateException("not an engine data file: magic is " + found);
        }
        int version = in.readInt();
        if (version != VERSION) {
            throw new IllegalStateException("unsupported data file version: " + version);
        }
    }

    static void writeRow(DataOutput out, List<ColumnSpec> columns, Object[] row) throws IOException {
        for (int i = 0; i < columns.size(); i++) {
            writeValue(out, columns.get(i).type(), row[i]);
        }
    }

    static Object[] readRow(DataInput in, List<ColumnSpec> columns) throws IOException {
        Object[] row = new Object[columns.size()];
        for (int i = 0; i < columns.size(); i++) {
            row[i] = readValue(in, columns.get(i).type());
        }
        return row;
    }

    static void writeValue(DataOutput out, ColumnType type, Object value) throws IOException {
        switch (type) {
            case STRING -> {
                byte[] bytes = ((String) value).getBytes(StandardCharsets.US_ASCII);
                out.writeInt(bytes.length);
                out.write(bytes);
            }
            case LONG -> out.writeLong((Long) value);
            case DOUBLE -> out.writeDouble((Double) value);
        }
    }

    static Object readValue(DataInput in, ColumnType type) throws IOException {
        return switch (type) {
            case STRING -> {
                byte[] bytes = new byte[in.readInt()];
                in.readFully(bytes);
                yield new String(bytes, StandardCharsets.US_ASCII);
            }
            case LONG -> in.readLong();
            case DOUBLE -> in.readDouble();
        };
    }
}

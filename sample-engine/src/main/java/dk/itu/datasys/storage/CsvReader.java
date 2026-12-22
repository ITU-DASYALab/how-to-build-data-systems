package dk.itu.datasys.storage;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Reads the headerless CSV the engine takes as input: line 1 is already data, and the n-th field of
 * every line belongs to the n-th column of the schema. Course CSV files are ASCII and contain no
 * quoted fields, so splitting on commas is enough.
 */
final class CsvReader {

    private CsvReader() { }

    static List<Object[]> readRows(Path csvPath, List<ColumnSpec> columns) {
        List<String> lines;
        try {
            lines = Files.readAllLines(csvPath, StandardCharsets.US_ASCII);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        List<Object[]> rows = new ArrayList<>();
        for (int i = 0; i < lines.size(); i++) {
            rows.add(parseLine(lines.get(i), columns, csvPath.getFileName().toString(), i + 1));
        }
        return rows;
    }

    /** Parses one line into typed values by position. The file name and line number name the culprit. */
    static Object[] parseLine(String line, List<ColumnSpec> columns, String fileName, int lineNumber) {
        String[] fields = line.split(",", -1);
        if (fields.length != columns.size()) {
            throw new IllegalArgumentException(fileName + " line " + lineNumber + ": expected "
                    + columns.size() + " fields but found " + fields.length);
        }
        Object[] row = new Object[columns.size()];
        for (int i = 0; i < columns.size(); i++) {
            ColumnSpec column = columns.get(i);
            try {
                row[i] = Values.parse(column.type(), fields[i]);
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException(fileName + " line " + lineNumber + ": cannot parse '"
                        + fields[i] + "' as " + column.type() + " for column " + column.name());
            }
        }
        return row;
    }
}

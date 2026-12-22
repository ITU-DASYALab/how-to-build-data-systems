package dk.itu.datasys.storage;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.json.JsonMapper;

/**
 * The persistent form of the engine's metadata: every table with its schema, its version number, and
 * the partitions of that version, with the min and max of every column in every partition. Keeping
 * the summaries here means select prunes without touching a data file, at the price of data files
 * that do not describe themselves.
 *
 * <p>This is a snapshot of what {@link TableVersions} holds in memory, and only of its newest
 * version: while the engine runs, metadata lives in main memory alone and this file is written once,
 * when the engine closes.
 */
record Catalog(List<Table> tables) {

    static final String FILE_NAME = "catalog.json";

    private static final JsonMapper MAPPER = JsonMapper.builder()
            .enable(SerializationFeature.INDENT_OUTPUT)
            .build();

    /** One table at one version: its schema and the partition list that version committed. */
    record Table(String name, List<ColumnSpec> columns, int version, List<Partition> partitions) { }

    /** One partition: where its rows start in the data file and one summary per column. */
    record Partition(long offset, int rowCount, List<Summary> summaries) { }

    /**
     * What one column looks like within one partition: its smallest and largest value, in textual
     * form, and the number of distinct values in it.
     *
     * <p>An {@code ndv} of 0 is not a count but an absence. A partition holds at least one row, so a
     * collected NDV is at least 1, and 0 is what a partition written before NDV existed reads back
     * as. {@link TableStats#ndv} is where that absence is turned into a number the estimator can use.
     */
    record Summary(String min, String max, long ndv) { }

    /** Reads the catalog of a data directory, or starts an empty one if the directory is new. */
    static Catalog load(Path dataDirectory) {
        Path file = dataDirectory.resolve(FILE_NAME);
        if (!Files.exists(file)) {
            return new Catalog(new ArrayList<>());
        }
        return MAPPER.readValue(file.toFile(), Catalog.class);
    }

    void save(Path dataDirectory) {
        MAPPER.writeValue(dataDirectory.resolve(FILE_NAME).toFile(), this);
    }
}

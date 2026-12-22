package dk.itu.datasys;

import dk.itu.datasys.storage.ColumnSpec;
import dk.itu.datasys.storage.ColumnType;
import dk.itu.datasys.storage.StorageEngine;
import java.net.URISyntaxException;
import java.nio.file.Path;
import java.util.List;

/**
 * The trips table of the exercise sheets, loaded into a temporary directory for a test to query.
 * Shared by the tests of the execution package and of the front door, which all need the same table.
 */
public final class TestTables {

    /** The schema of trips, as the exercises declare it. */
    public static final List<ColumnSpec> TRIPS = List.of(
            new ColumnSpec("city", ColumnType.STRING),
            new ColumnSpec("distance", ColumnType.LONG),
            new ColumnSpec("price", ColumnType.DOUBLE));

    private TestTables() { }

    /** An engine on the directory, with trips created and the named CSV copied into it. */
    public static StorageEngine loaded(Path directory, String csvFileName, int maxRowsPerPartition) {
        StorageEngine engine = new StorageEngine(directory, maxRowsPerPartition);
        engine.createTable("trips", TRIPS);
        engine.copyFile("trips", csv(csvFileName));
        return engine;
    }

    /**
     * The four tables of the join testbed, created and loaded from their CSV files. Every column name
     * carries its table's prefix, which is what lets unqualified names resolve across a FROM list.
     */
    public static StorageEngine joinTestbed(Path directory, int maxRowsPerPartition) {
        StorageEngine engine = new StorageEngine(directory, maxRowsPerPartition);
        engine.createTable("customers", List.of(
                new ColumnSpec("c_custkey", ColumnType.LONG),
                new ColumnSpec("c_name", ColumnType.STRING),
                new ColumnSpec("c_city", ColumnType.STRING)));
        engine.createTable("products", List.of(
                new ColumnSpec("p_prodkey", ColumnType.LONG),
                new ColumnSpec("p_name", ColumnType.STRING),
                new ColumnSpec("p_price", ColumnType.DOUBLE)));
        engine.createTable("orders", List.of(
                new ColumnSpec("o_orderkey", ColumnType.LONG),
                new ColumnSpec("o_custkey", ColumnType.LONG),
                new ColumnSpec("o_prodkey", ColumnType.LONG),
                new ColumnSpec("o_quantity", ColumnType.LONG)));
        engine.createTable("cities", List.of(
                new ColumnSpec("ct_city", ColumnType.STRING),
                new ColumnSpec("ct_country", ColumnType.STRING),
                new ColumnSpec("ct_population", ColumnType.LONG)));
        for (String tableName : List.of("customers", "products", "orders", "cities")) {
            engine.copyFile(tableName, csv(tableName + ".csv"));
        }
        return engine;
    }

    /** The absolute path of a CSV file in src/test/resources. */
    public static String csv(String fileName) {
        try {
            return Path.of(TestTables.class.getResource("/" + fileName).toURI()).toString();
        } catch (URISyntaxException e) {
            throw new IllegalStateException(e);
        }
    }
}

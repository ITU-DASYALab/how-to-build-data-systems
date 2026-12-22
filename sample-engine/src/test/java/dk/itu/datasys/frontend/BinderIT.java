package dk.itu.datasys.frontend;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;

import dk.itu.datasys.storage.ColumnSpec;
import dk.itu.datasys.storage.ColumnType;
import dk.itu.datasys.storage.StorageEngine;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Binds parsed statements against a real catalog, the one an engine wrote on a temporary directory. */
class BinderIT {

    private static final List<ColumnSpec> TRIPS = List.of(
            new ColumnSpec("city", ColumnType.STRING),
            new ColumnSpec("distance", ColumnType.LONG),
            new ColumnSpec("price", ColumnType.DOUBLE));

    /** A second table to join trips with. Its distance column is what makes that name ambiguous. */
    private static final List<ColumnSpec> STOPS = List.of(
            new ColumnSpec("s_city", ColumnType.STRING),
            new ColumnSpec("s_origin", ColumnType.STRING),
            new ColumnSpec("s_stops", ColumnType.LONG),
            new ColumnSpec("distance", ColumnType.LONG));

    @Test
    void acceptsStatementsThatMatchTheCatalog(@TempDir Path directory) {
        Binder binder = binderOn(directory);
        for (Statement statement : new SqlParser().parse("""
                CREATE TABLE routes (origin STRING, stops LONG);
                COPY trips FROM 'trips.csv';
                SELECT * FROM trips;
                SELECT * FROM trips WHERE city = 'Odense';
                SELECT * FROM trips WHERE distance > 100;
                SELECT * FROM trips WHERE price < 50.0;
                SELECT * FROM trips WHERE distance > 100 AND city = 'Odense';
                SELECT * FROM trips, stops WHERE city = s_city;
                SELECT * FROM trips, stops WHERE city = s_city AND price < 50.0 AND s_stops > 2;
                DELETE FROM trips;
                DELETE FROM trips WHERE city = 'Odense';
                DELETE FROM trips WHERE distance > 100;
                """)) {
            assertDoesNotThrow(() -> binder.bind(statement), statement.toString());
        }
    }

    @Test
    void rejectsAColumnTwoTablesOfTheFromListShare(@TempDir Path directory) {
        // Both tables have a distance column, so the name alone does not say which one is meant
        assertRejects(binderOn(directory), "SELECT * FROM trips, stops WHERE distance > 100;");
    }

    @Test
    void rejectsAJoinOfTwoColumnsOfDifferentTypes(@TempDir Path directory) {
        // A STRING key never equals a LONG key, so the join would return no rows rather than fail
        assertRejects(binderOn(directory), "SELECT * FROM trips, stops WHERE city = s_stops;");
    }

    @Test
    void rejectsAJoinWhoseTwoSidesLandInTheSameTable(@TempDir Path directory) {
        assertRejects(binderOn(directory), "SELECT * FROM trips, stops WHERE s_city = s_origin;");
    }

    @Test
    void rejectsAFromListThatNamesATableTwice(@TempDir Path directory) {
        assertRejects(binderOn(directory), "SELECT * FROM trips, trips WHERE city = city;");
    }

    @Test
    void rejectsAnUnknownTable(@TempDir Path directory) {
        Binder binder = binderOn(directory);
        assertRejects(binder, "SELECT * FROM routes;");
        assertRejects(binder, "COPY routes FROM 'routes.csv';");
        assertRejects(binder, "DELETE FROM routes;");
    }

    @Test
    void rejectsAnUnknownColumn(@TempDir Path directory) {
        Binder binder = binderOn(directory);
        assertRejects(binder, "SELECT * FROM trips WHERE duration > 100;");
        assertRejects(binder, "DELETE FROM trips WHERE duration > 100;");
    }

    @Test
    void rejectsAConstantOfTheWrongJavaType(@TempDir Path directory) {
        Binder binder = binderOn(directory);
        assertRejects(binder, "SELECT * FROM trips WHERE distance = 'x';");
        assertRejects(binder, "SELECT * FROM trips WHERE city = 12;");
        // A DOUBLE column takes a Double. A whole number parses as Long, which is no widening candidate.
        assertRejects(binder, "SELECT * FROM trips WHERE price = 50;");
        assertRejects(binder, "DELETE FROM trips WHERE distance = 'x';");
    }

    @Test
    void rejectsACreateTableThatRepeatsAColumnName(@TempDir Path directory) {
        assertRejects(binderOn(directory), "CREATE TABLE routes (origin STRING, origin LONG);");
    }

    /** Asserts that the single statement in the SQL parses but does not bind. */
    private static void assertRejects(Binder binder, String sqlText) {
        Statement statement = new SqlParser().parse(sqlText).getFirst();
        assertThrows(IllegalArgumentException.class, () -> binder.bind(statement), sqlText);
    }

    /** A binder over an engine that knows the two tables above and nothing else. */
    private static Binder binderOn(Path directory) {
        StorageEngine engine = new StorageEngine(directory);
        engine.createTable("trips", TRIPS);
        engine.createTable("stops", STOPS);
        return new Binder(engine);
    }
}

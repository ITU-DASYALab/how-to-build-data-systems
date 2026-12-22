package dk.itu.datasys;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The join testbed of the exercise through the front door. Every key of every order finds a partner,
 * so the three unfiltered queries return one row per order and the filtered one drops Bob's.
 *
 * <p>The rows are compared sorted, because a hash join emits them in the order its probe side
 * produces them and neither this engine nor DuckDB promises anything about that order.
 *
 * <p>The last two tests read the engine's own log, which is where the plan is recorded and where
 * week 12's benchmark will find it. Each of them takes the length of the live log file before the
 * run and reads what the run appended to it.
 */
class JoinIT {

    /** Where the log of a run lands, relative to the working directory, as log4j2.xml sets it. */
    private static final Path LOG = Path.of("logs", "engine.log");

    /** The four-table query, which the two orders disagree about the most. */
    private static final String FOUR_TABLES = """
            SELECT * FROM orders, customers, products, cities
            WHERE o_custkey = c_custkey AND o_prodkey = p_prodkey AND c_city = ct_city;
            """;

    private static final String TESTBED = """
            CREATE TABLE customers (c_custkey LONG, c_name STRING, c_city STRING);
            CREATE TABLE products (p_prodkey LONG, p_name STRING, p_price DOUBLE);
            CREATE TABLE orders (o_orderkey LONG, o_custkey LONG, o_prodkey LONG, o_quantity LONG);
            CREATE TABLE cities (ct_city STRING, ct_country STRING, ct_population LONG);
            COPY customers FROM '%s';
            COPY products FROM '%s';
            COPY orders FROM '%s';
            COPY cities FROM '%s';
            """.formatted(TestTables.csv("customers.csv"), TestTables.csv("products.csv"),
            TestTables.csv("orders.csv"), TestTables.csv("cities.csv"));

    private final ByteArrayOutputStream out = new ByteArrayOutputStream();
    private final ByteArrayOutputStream err = new ByteArrayOutputStream();

    @Test
    void joinsTwoTables(@TempDir Path directory) throws IOException {
        List<String> rows = query(directory, "SELECT * FROM orders, customers WHERE o_custkey = c_custkey;");

        assertEquals(List.of(
                "100,1,10,1,1,Alice,Copenhagen",
                "101,2,11,2,2,Bob,Aarhus",
                "102,3,10,1,3,Carol,Copenhagen",
                "103,1,11,1,1,Alice,Copenhagen"), rows);
    }

    @Test
    void joinsThreeTables(@TempDir Path directory) throws IOException {
        List<String> rows = query(directory, """
                SELECT * FROM orders, customers, products
                WHERE o_custkey = c_custkey AND o_prodkey = p_prodkey;
                """);

        assertEquals(List.of(
                "100,1,10,1,1,Alice,Copenhagen,10,Bike,2999.0",
                "101,2,11,2,2,Bob,Aarhus,11,Helmet,299.0",
                "102,3,10,1,3,Carol,Copenhagen,10,Bike,2999.0",
                "103,1,11,1,1,Alice,Copenhagen,11,Helmet,299.0"), rows);
    }

    /** A chain of four: the city of the customer of the order joins the cities table. */
    @Test
    void joinsFourTables(@TempDir Path directory) throws IOException {
        List<String> rows = query(directory, """
                SELECT * FROM orders, customers, products, cities
                WHERE o_custkey = c_custkey AND o_prodkey = p_prodkey AND c_city = ct_city;
                """);

        assertEquals(List.of(
                "100,1,10,1,1,Alice,Copenhagen,10,Bike,2999.0,Copenhagen,Denmark,1400000",
                "101,2,11,2,2,Bob,Aarhus,11,Helmet,299.0,Aarhus,Denmark,290000",
                "102,3,10,1,3,Carol,Copenhagen,10,Bike,2999.0,Copenhagen,Denmark,1400000",
                "103,1,11,1,1,Alice,Copenhagen,11,Helmet,299.0,Copenhagen,Denmark,1400000"), rows);
    }

    /** The filter is on customers, below the join, and Bob of Aarhus loses his order to it. */
    @Test
    void filtersBelowTheJoins(@TempDir Path directory) throws IOException {
        List<String> rows = query(directory, """
                SELECT * FROM orders, customers, products
                WHERE o_custkey = c_custkey AND o_prodkey = p_prodkey AND c_city = 'Copenhagen';
                """);

        assertEquals(List.of(
                "100,1,10,1,1,Alice,Copenhagen,10,Bike,2999.0",
                "102,3,10,1,3,Carol,Copenhagen,10,Bike,2999.0",
                "103,1,11,1,1,Alice,Copenhagen,11,Helmet,299.0"), rows);
    }

    @Test
    void reportsAFromListNoJoinPredicateConnects(@TempDir Path directory) throws IOException {
        int status = run(directory, TESTBED + "SELECT * FROM orders, customers;\n");

        assertEquals(1, status);
        assertEquals("", out.toString(UTF_8));
        assertTrue(err.toString(UTF_8).contains("no join predicate connects"), err.toString(UTF_8));
    }

    /**
     * The metamorphic property the whole reordering rests on: two different plans, one set of rows.
     * The comparison is on whole CSV lines, so a plan that emitted its columns in the order it built
     * them would fail here rather than against DuckDB.
     */
    @Test
    void returnsTheSameRowsUnderTwoDifferentJoinOrders(@TempDir Path directory) throws IOException {
        long logged = logSize();

        List<String> optimized = query(directory.resolve("optimized"), FOUR_TABLES);
        List<String> syntax = query(directory.resolve("syntax"), FOUR_TABLES, "-j", "syntax");

        assertEquals(syntax, optimized);
        assertEquals(List.of("joinOrder=customers;cities;orders;products mode=optimized",
                "joinOrder=orders;customers;products;cities mode=syntax"), plans(logged));
    }

    /**
     * Every executed join leaves one line with what the planner expected and what it produced. Both
     * numbers on one line is what makes the estimate error of a run recoverable, which is Part 3's
     * core metric, and the lines come out bottom-up, in the order the joins close.
     */
    @Test
    void logsTheEstimateAndTheActualSizeOfEveryJoinItRuns(@TempDir Path directory) throws IOException {
        long logged = logSize();

        query(directory, FOUR_TABLES);

        assertEquals(List.of(
                "tables=customers;cities estRows=3 rowsBuild=2 keys=2 rowsProbe=3 rowsOut=3",
                "tables=customers;cities;orders estRows=4 rowsBuild=3 keys=3 rowsProbe=4 rowsOut=4",
                "tables=customers;cities;orders;products estRows=4 rowsBuild=2 keys=2 rowsProbe=4 rowsOut=4"),
                joins(logged));
    }

    /** Loads the testbed, runs the query, and returns its rows sorted, as DuckDB's are compared. */
    private List<String> query(Path directory, String sqlText, String... flags) throws IOException {
        out.reset();
        assertEquals(0, run(directory, TESTBED + sqlText, flags), err.toString(UTF_8));
        return Arrays.stream(out.toString(UTF_8).split("\n")).sorted().toList();
    }

    private int run(Path directory, String sqlText, String... flags) throws IOException {
        Files.createDirectories(directory);
        Path script = Files.writeString(directory.resolve("script.sql"), sqlText);
        List<String> arguments = new ArrayList<>(List.of(flags));
        arguments.addAll(List.of("-f", script.toString()));
        return Engine.run(arguments.toArray(String[]::new), print(out), print(err),
                directory.resolve("data"));
    }

    /** The join order and the mode of every SELECT logged since the log was this long. */
    private static List<String> plans(long logged) throws IOException {
        return logSince(logged).filter(line -> line.contains("statement=SELECT"))
                .map(line -> line.substring(line.indexOf("joinOrder="), line.indexOf(" rowsOut=")))
                .toList();
    }

    /** The line every hash join writes when it closes, which is the only one with both sizes on it. */
    private static List<String> joins(long logged) throws IOException {
        return logSince(logged).filter(line -> line.contains("estRows=") && line.contains("rowsOut="))
                .map(line -> line.substring(line.indexOf("tables=")))
                .toList();
    }

    private static long logSize() throws IOException {
        return Files.exists(LOG) ? Files.size(LOG) : 0;
    }

    /** What a run appended to the live log file, read from the length it had before the run. */
    private static Stream<String> logSince(long logged) throws IOException {
        byte[] bytes = Files.readAllBytes(LOG);
        return new String(bytes, (int) logged, bytes.length - (int) logged, UTF_8).lines();
    }

    private static PrintStream print(ByteArrayOutputStream bytes) {
        return new PrintStream(bytes, true, UTF_8);
    }
}

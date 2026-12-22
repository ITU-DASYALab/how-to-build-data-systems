package dk.itu.datasys.frontend;

import static org.junit.jupiter.api.Assertions.assertEquals;

import dk.itu.datasys.storage.ColumnSpec;
import dk.itu.datasys.storage.ColumnType;
import dk.itu.datasys.storage.Comparison;
import java.util.List;
import org.junit.jupiter.api.Test;

class SqlPrinterTest {

    /** Every shape the grammar accepts, including all three literal types and negative numbers. */
    private static final String EVERY_SHAPE = """
            CREATE TABLE trips (city STRING, distance LONG, price DOUBLE);
            CREATE TABLE one (only LONG);
            COPY trips FROM 'trips.csv';
            SELECT * FROM trips;
            SELECT * FROM trips WHERE city = 'Odense';
            SELECT * FROM trips WHERE distance < 100;
            SELECT * FROM trips WHERE price > 23.5;
            SELECT * FROM trips WHERE distance = -1;
            SELECT * FROM trips WHERE price = -1.5;
            SELECT * FROM trips WHERE distance > 100 AND city = 'Odense';
            SELECT * FROM orders, customers;
            SELECT * FROM orders, customers WHERE o_custkey = c_custkey;
            SELECT * FROM orders, customers, products, cities
            WHERE o_custkey = c_custkey AND o_prodkey = p_prodkey AND c_city = ct_city;
            DELETE FROM trips;
            DELETE FROM trips WHERE city = 'Odense';
            DELETE FROM trips WHERE distance > 100;
            """;

    private final SqlParser parser = new SqlParser();
    private final SqlPrinter printer = new SqlPrinter();

    @Test
    void parsingAPrintedStatementGivesBackTheSameStatement() {
        for (Statement statement : parser.parse(EVERY_SHAPE)) {
            assertEquals(List.of(statement), parser.parse(printer.print(statement)),
                    "round trip failed for " + printer.print(statement));
        }
    }

    @Test
    void printsKeywordsInUpperCaseAndDropsComments() {
        assertEquals("SELECT * FROM trips WHERE distance > 100;",
                printer.print(parser.parse("select * from trips where distance > 100; -- noise").getFirst()));
        assertEquals("DELETE FROM trips WHERE city = 'Odense';",
                printer.print(parser.parse("delete from trips where city = 'Odense';").getFirst()));
    }

    /** Filters come before joins whatever order they were typed in, and reparsing sorts them back. */
    @Test
    void printsTheFiltersOfAWhereClauseBeforeItsJoins() {
        assertEquals("SELECT * FROM orders, customers WHERE o_quantity > 1 AND o_custkey = c_custkey;",
                printer.print(parser.parse("""
                        SELECT * FROM orders, customers
                        WHERE o_custkey = c_custkey AND o_quantity > 1;
                        """).getFirst()));
    }

    @Test
    void printsColumnDefinitionsSeparatedByCommas() {
        assertEquals("city STRING, distance LONG", SqlPrinter.columnList(List.of(
                new ColumnSpec("city", ColumnType.STRING),
                new ColumnSpec("distance", ColumnType.LONG))));
        assertEquals("only LONG", SqlPrinter.columnList(List.of(new ColumnSpec("only", ColumnType.LONG))));
    }

    @Test
    void quotesStringConstantsAndLeavesNumbersBare() {
        assertEquals("'Odense'", SqlPrinter.constant("Odense"));
        assertEquals("100", SqlPrinter.constant(100L));
        assertEquals("23.5", SqlPrinter.constant(23.5));
        assertEquals("-1.5", SqlPrinter.constant(-1.5));
    }

    @Test
    void printsTheOperatorSymbolOfEachComparison() {
        assertEquals("=", SqlPrinter.symbol(Comparison.EQUALS));
        assertEquals("<", SqlPrinter.symbol(Comparison.LESS_THAN));
        assertEquals(">", SqlPrinter.symbol(Comparison.GREATER_THAN));
    }

    @Test
    void printsAPredicateAsColumnOperatorConstant() {
        assertEquals("distance > 100",
                SqlPrinter.print(new Predicate("distance", Comparison.GREATER_THAN, 100L)));
        assertEquals("city = 'Odense'",
                SqlPrinter.print(new Predicate("city", Comparison.EQUALS, "Odense")));
    }

    @Test
    void printsAJoinAsColumnEqualsColumn() {
        assertEquals("o_custkey = c_custkey",
                SqlPrinter.print(new JoinPredicate("o_custkey", "c_custkey")));
    }
}

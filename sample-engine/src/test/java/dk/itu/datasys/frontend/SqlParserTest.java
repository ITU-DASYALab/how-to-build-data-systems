package dk.itu.datasys.frontend;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import dk.itu.datasys.storage.ColumnSpec;
import dk.itu.datasys.storage.ColumnType;
import dk.itu.datasys.storage.Comparison;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class SqlParserTest {

    private final SqlParser parser = new SqlParser();

    @Test
    void parsesEveryStatementShapeIntoItsAst() {
        List<Statement> statements = parser.parse("""
                CREATE TABLE trips (city STRING, distance LONG, price DOUBLE);
                COPY trips FROM 'trips.csv';
                SELECT * FROM trips WHERE distance > 100;
                SELECT * FROM trips;
                DELETE FROM trips WHERE city = 'Odense';
                DELETE FROM trips;
                """);

        assertEquals(new CreateTableStatement("trips", List.of(
                new ColumnSpec("city", ColumnType.STRING),
                new ColumnSpec("distance", ColumnType.LONG),
                new ColumnSpec("price", ColumnType.DOUBLE))), statements.get(0));
        assertEquals(new CopyStatement("trips", "trips.csv"), statements.get(1));
        assertEquals(select(new Predicate("distance", Comparison.GREATER_THAN, 100L)), statements.get(2));
        assertEquals(select(), statements.get(3));
        assertEquals(new DeleteStatement("trips",
                Optional.of(new Predicate("city", Comparison.EQUALS, "Odense"))), statements.get(4));
        assertEquals(new DeleteStatement("trips", Optional.empty()), statements.get(5));
    }

    @Test
    void readsAllThreeComparisons() {
        assertEquals(Comparison.EQUALS, predicateOf("SELECT * FROM trips WHERE city = 'Odense';").comparison());
        assertEquals(Comparison.LESS_THAN, predicateOf("SELECT * FROM trips WHERE distance < 100;").comparison());
        assertEquals(Comparison.GREATER_THAN, predicateOf("SELECT * FROM trips WHERE price > 1.5;").comparison());
    }

    @Test
    void typesLiteralsByTheirFormNotByTheColumn() {
        assertEquals(12L, constantOf("SELECT * FROM trips WHERE c = 12;"));
        assertEquals(12.0, constantOf("SELECT * FROM trips WHERE c = 12.0;"));
        assertEquals("12", constantOf("SELECT * FROM trips WHERE c = '12';"));
        assertEquals(-1L, constantOf("SELECT * FROM trips WHERE c = -1;"));
        assertEquals(-1.5, constantOf("SELECT * FROM trips WHERE c = -1.5;"));
    }

    /** A column against a constant is a filter, a column against a column a join, in that one clause. */
    @Test
    void sortsTheConjunctsOfAWhereClauseIntoFiltersAndJoins() {
        assertEquals(new SelectStatement(
                        List.of("orders", "customers", "products"),
                        List.of(new Predicate("c_city", Comparison.EQUALS, "Copenhagen")),
                        List.of(new JoinPredicate("o_custkey", "c_custkey"),
                                new JoinPredicate("o_prodkey", "p_prodkey"))),
                parser.parse("""
                        SELECT * FROM orders, customers, products
                        WHERE o_custkey = c_custkey AND o_prodkey = p_prodkey
                          AND c_city = 'Copenhagen';
                        """).getFirst());
    }

    @Test
    void parsesATableListWithoutAWhereClause() {
        assertEquals(new SelectStatement(List.of("orders", "customers"), List.of(), List.of()),
                parser.parse("SELECT * FROM orders, customers;").getFirst());
    }

    /** AND chains several filters over one table, which was an extra of Part 1 and is baseline now. */
    @Test
    void parsesAChainOfFiltersOverOneTable() {
        assertEquals(select(new Predicate("distance", Comparison.GREATER_THAN, 100L),
                        new Predicate("city", Comparison.EQUALS, "Odense")),
                parser.parse("SELECT * FROM trips WHERE distance > 100 AND city = 'Odense';").getFirst());
    }

    @Test
    void ignoresKeywordCasingButKeepsIdentifierCasing() {
        assertEquals(new SelectStatement(List.of("Trips"), List.of(), List.of()),
                parser.parse("select * from Trips;").getFirst());
        assertEquals(new CreateTableStatement("Trips", List.of(new ColumnSpec("City", ColumnType.STRING))),
                parser.parse("create table Trips (City string);").getFirst());
    }

    @Test
    void skipsCommentsAndWhitespace() {
        assertEquals(List.of(select()), parser.parse("""
                -- a leading comment
                SELECT   *
                    FROM   trips ;     -- a trailing comment
                """));
    }

    @Test
    void reportsTheLineAndColumnOfASyntaxError() {
        assertPosition("SELECT * FROM trips", 1, 19);                 // missing ';'
        assertPosition("CREATE TABLE trips (city STRING;", 1, 31);    // unbalanced parens
        assertPosition("CREATE TABLE trips (city TEXT);", 1, 25);     // unknown type name
        assertPosition("COPY trips FROM 'trips.csv;", 1, 16);         // unterminated string literal
        assertPosition("SELECT * trips;", 1, 9);                      // missing FROM
    }

    @Test
    void countsLinesFromOneAndColumnsFromZero() {
        assertPosition("CREATE TABLE trips (city STRING);\nSELECT * trips;", 2, 9);
    }

    /** Asserts that parsing fails and that the error names this position. */
    private void assertPosition(String sqlText, int line, int column) {
        SqlParseException e = assertThrows(SqlParseException.class, () -> parser.parse(sqlText), sqlText);
        assertEquals(line, e.line(), sqlText);
        assertEquals(column, e.column(), sqlText);
    }

    /** A SELECT over trips with these filters and no join, the shape of every single-table query. */
    private static SelectStatement select(Predicate... filters) {
        return new SelectStatement(List.of("trips"), List.of(filters), List.of());
    }

    private Predicate predicateOf(String sqlText) {
        return ((SelectStatement) parser.parse(sqlText).getFirst()).filters().getFirst();
    }

    private Object constantOf(String sqlText) {
        return predicateOf(sqlText).constant();
    }
}

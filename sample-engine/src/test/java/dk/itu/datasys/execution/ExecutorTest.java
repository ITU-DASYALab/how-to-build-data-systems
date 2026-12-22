package dk.itu.datasys.execution;

import static org.junit.jupiter.api.Assertions.assertEquals;

import dk.itu.datasys.TestTables;
import dk.itu.datasys.frontend.CopyStatement;
import dk.itu.datasys.frontend.CreateTableStatement;
import dk.itu.datasys.frontend.DeleteStatement;
import dk.itu.datasys.frontend.JoinPredicate;
import dk.itu.datasys.frontend.Predicate;
import dk.itu.datasys.frontend.SelectStatement;
import dk.itu.datasys.storage.Comparison;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class ExecutorTest {

    @Test
    void logsAStatementAsSqlWithoutTheCommasThatWouldSplitTheLogLine() {
        assertEquals("CREATE TABLE trips (city STRING; distance LONG; price DOUBLE);",
                Executor.sqlForLog(new CreateTableStatement("trips", TestTables.TRIPS)));
        assertEquals("COPY trips FROM 'trips.csv';",
                Executor.sqlForLog(new CopyStatement("trips", "trips.csv")));
        assertEquals("SELECT * FROM trips WHERE city = 'Odense';",
                Executor.sqlForLog(new SelectStatement(List.of("trips"),
                        List.of(new Predicate("city", Comparison.EQUALS, "Odense")), List.of())));
        assertEquals("SELECT * FROM orders; customers WHERE o_custkey = c_custkey;",
                Executor.sqlForLog(new SelectStatement(List.of("orders", "customers"), List.of(),
                        List.of(new JoinPredicate("o_custkey", "c_custkey")))));
        assertEquals("DELETE FROM trips WHERE distance > 100;",
                Executor.sqlForLog(new DeleteStatement("trips",
                        Optional.of(new Predicate("distance", Comparison.GREATER_THAN, 100L)))));
    }

    /** The tables and the pinned versions of a join are one log field each, ';' separated inside. */
    @Test
    void writesSeveralValuesAsOneFieldOfALogLine() {
        assertEquals("orders;customers", Executor.field(List.of("orders", "customers")));
        assertEquals("1;3", Executor.field(List.of(1, 3)));
        assertEquals("trips", Executor.field(List.of("trips")));
    }

    @Test
    void writesARowAsHeaderlessCsv() {
        assertEquals("Copenhagen,12,23.5", Executor.toCsv(new Object[] {"Copenhagen", 12L, 23.5}));
        // A DOUBLE keeps its decimal point, as it does in DuckDB's CSV output
        assertEquals("Aarhus,187,301.0", Executor.toCsv(new Object[] {"Aarhus", 187L, 301.0}));
    }
}

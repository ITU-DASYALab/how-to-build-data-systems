package dk.itu.datasys.execution;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dk.itu.datasys.TestTables;
import dk.itu.datasys.storage.Comparison;
import java.util.List;
import org.junit.jupiter.api.Test;

class FilterOperatorTest {

    private static final List<Object[]> ROWS = List.of(
            new Object[] {"Copenhagen", 12L, 23.5},
            new Object[] {"Aarhus", 187L, 301.0},
            new Object[] {"Odense", 95L, 120.75},
            new Object[] {"Esbjerg", 299L, 450.25});

    @Test
    void passesOnOnlyTheRowsThatMatch() {
        assertEquals(List.of("Aarhus", "Esbjerg"), cities("distance", Comparison.GREATER_THAN, 100L));
    }

    @Test
    void comparesEveryColumnTypeTheWayTheEngineDoes() {
        assertEquals(List.of("Odense"), cities("city", Comparison.EQUALS, "Odense"));
        assertEquals(List.of("Aarhus"), cities("city", Comparison.LESS_THAN, "Copenhagen"));
        assertEquals(List.of("Copenhagen", "Odense"), cities("price", Comparison.LESS_THAN, 200.0));
        assertEquals(List.of("Aarhus", "Esbjerg"), cities("price", Comparison.GREATER_THAN, 200.0));
    }

    @Test
    void returnsNothingWhenNoRowMatches() {
        assertEquals(List.of(), cities("distance", Comparison.GREATER_THAN, 1000L));
    }

    @Test
    void closesItsChild() {
        ListOperator child = new ListOperator(ROWS);
        new FilterOperator(child, predicate("distance", Comparison.GREATER_THAN, 100L)).rows();
        assertTrue(child.closed());
    }

    /** The cities of the rows that pass the predicate, in the order the filter emits them. */
    private static List<Object> cities(String columnName, Comparison comparison, Object constant) {
        Operator filter = new FilterOperator(new ListOperator(ROWS), predicate(columnName, comparison, constant));
        return filter.rows().stream().map(row -> row[0]).toList();
    }

    private static ColumnPredicate predicate(String columnName, Comparison comparison, Object constant) {
        return ColumnPredicate.of(TestTables.TRIPS, columnName, comparison, constant);
    }
}

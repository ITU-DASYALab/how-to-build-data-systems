package dk.itu.datasys.execution;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;

class ProjectOperatorTest {

    /** A join of orders and customers whose sides came out the other way round, put back in order. */
    @Test
    void emitsTheColumnsInTheOrderItWasGiven() {
        List<Object[]> projected = project(new int[] {2, 3, 0, 1}, row(1L, "Alice", 100L, 1L));

        assertArrayEquals(row(100L, 1L, 1L, "Alice"), projected.getFirst());
    }

    @Test
    void projectsEveryRowOfItsChild() {
        List<Object[]> projected = project(new int[] {1, 0}, row(1L, 2L), row(3L, 4L));

        assertEquals(List.of(2L, 4L), projected.stream().map(row -> row[0]).toList());
    }

    @Test
    void returnsNothingForAChildWithoutRows() {
        assertEquals(List.of(), project(new int[] {0}));
    }

    @Test
    void closesItsChild() {
        ListOperator child = new ListOperator(rows(row(1L)));

        new ProjectOperator(child, new int[] {0}).rows();

        assertTrue(child.closed());
    }

    private static List<Object[]> project(int[] columns, Object[]... rows) {
        return new ProjectOperator(new ListOperator(rows(rows)), columns).rows();
    }

    private static Object[] row(Object... values) {
        return values;
    }

    private static List<Object[]> rows(Object[]... rows) {
        return List.of(rows);
    }
}

package dk.itu.datasys.execution;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * The join on its own, over rows served from lists. Both sides are two-column rows whose first column
 * is the key, so an output row is four columns: the build row's two, then the probe row's two.
 */
class HashJoinOperatorTest {

    @Test
    void joinsMatchingRowsAndPutsTheBuildColumnsFirst() {
        List<Object[]> joined = join(rows(row(1L, "build")), rows(row(1L, "probe")));

        assertEquals(1, joined.size());
        assertArrayEquals(row(1L, "build", 1L, "probe"), joined.getFirst());
    }

    /** Two build rows and three probe rows on one key are six output rows: the cursor emits them all. */
    @Test
    void multipliesDuplicateKeysOnBothSides() {
        List<Object[]> joined = join(
                rows(row(1L, "b1"), row(1L, "b2")),
                rows(row(1L, "p1"), row(1L, "p2"), row(1L, "p3")));

        assertEquals(6, joined.size());
        assertEquals(List.of("b1", "b2", "b1", "b2", "b1", "b2"),
                joined.stream().map(row -> row[1]).toList());
    }

    /** An inner join, so a row without a partner on the other side is dropped rather than padded. */
    @Test
    void dropsRowsWithoutAPartner() {
        List<Object[]> joined = join(
                rows(row(1L, "b1"), row(2L, "b2")),
                rows(row(2L, "p2"), row(3L, "p3")));

        assertEquals(1, joined.size());
        assertArrayEquals(row(2L, "b2", 2L, "p2"), joined.getFirst());
    }

    @Test
    void returnsNothingWhenTheBuildSideIsEmpty() {
        assertEquals(List.of(), join(rows(), rows(row(1L, "probe"))));
    }

    @Test
    void returnsNothingWhenTheProbeSideIsEmpty() {
        assertEquals(List.of(), join(rows(row(1L, "build")), rows()));
    }

    /** A drained join closes both of its children, whatever it emitted. */
    @Test
    void closesBothChildren() {
        ListOperator build = new ListOperator(rows(row(1L, "build")));
        ListOperator probe = new ListOperator(rows(row(9L, "probe")));

        new HashJoinOperator(build, probe, 0, 0, "build;probe", 1).rows();

        assertEquals(List.of(true, true), List.of(build.closed(), probe.closed()));
    }

    /** The estimate is planning's, carried through execution untouched so that close() can report it. */
    @Test
    void keepsTheEstimateItWasPlannedWith() {
        HashJoinOperator join = new HashJoinOperator(new ListOperator(rows(row(1L, "build"))),
                new ListOperator(rows(row(1L, "probe"))), 0, 0, "build;probe", 7);

        assertEquals(1, join.rows().size());
        assertEquals(7, join.estRows());
    }

    /** Drains a join of the two sides, keyed on the first column of each. */
    private static List<Object[]> join(List<Object[]> build, List<Object[]> probe) {
        return new HashJoinOperator(new ListOperator(build), new ListOperator(probe), 0, 0,
                "build;probe", 1).rows();
    }

    private static Object[] row(Object... values) {
        return values;
    }

    private static List<Object[]> rows(Object[]... rows) {
        return List.of(rows);
    }
}

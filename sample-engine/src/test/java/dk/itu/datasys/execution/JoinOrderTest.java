package dk.itu.datasys.execution;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dk.itu.datasys.frontend.JoinPredicate;
import dk.itu.datasys.frontend.JoinedSchema;
import dk.itu.datasys.storage.ColumnSpec;
import dk.itu.datasys.storage.ColumnType;
import dk.itu.datasys.storage.TableStats;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * The search on statistics written by hand, which is the only way to see it choose: three tables in
 * which the FROM list is the worst order there is.
 *
 * <p>A thousand orders belong to ten customers who live in two cities. Joining orders first, as the
 * FROM list asks, produces a thousand rows and then carries them through the second join. Joining
 * the two small tables first produces ten, and the thousand rows of orders are only ever touched
 * once. Both orders end at the same result, and one of them holds a hundredth of the rows on the way.
 */
class JoinOrderTest {

    private static final JoinedSchema SCHEMA = new JoinedSchema(
            List.of("orders", "customers", "cities"),
            List.of(List.of(new ColumnSpec("o_orderkey", ColumnType.LONG),
                            new ColumnSpec("o_custkey", ColumnType.LONG)),
                    List.of(new ColumnSpec("c_custkey", ColumnType.LONG),
                            new ColumnSpec("c_city", ColumnType.STRING)),
                    List.of(new ColumnSpec("ct_city", ColumnType.STRING),
                            new ColumnSpec("ct_country", ColumnType.STRING))));

    private static final List<TableStats> STATS = List.of(
            new TableStats(1000, Map.of("o_orderkey", 1000L, "o_custkey", 10L)),
            new TableStats(10, Map.of("c_custkey", 10L, "c_city", 2L)),
            new TableStats(2, Map.of("ct_city", 2L, "ct_country", 2L)));

    private static final List<JoinPredicate> JOINS = List.of(
            new JoinPredicate("o_custkey", "c_custkey"),
            new JoinPredicate("c_city", "ct_city"));

    @Test
    void startsFromTheJoinItExpectsToBeSmallestAndAddsTheCheapestTableNext() {
        JoinOrder order = JoinOrder.of(JoinMode.OPTIMIZED, SCHEMA, STATS, JOINS);

        assertEquals(List.of("customers", "cities", "orders"), names(order));
        assertEquals(List.of(10L, 1000L), order.steps().stream().map(JoinOrder.Step::estRows).toList());
    }

    /** The same query in FROM-list order carries a thousand rows through both of its joins. */
    @Test
    void keepsTheFromListOrderUnderTheSyntaxFlag() {
        JoinOrder order = JoinOrder.of(JoinMode.SYNTAX, SCHEMA, STATS, JOINS);

        assertEquals(List.of("orders", "customers", "cities"), names(order));
        assertEquals(List.of(1000L, 1000L), order.steps().stream().map(JoinOrder.Step::estRows).toList());
    }

    /** The smaller estimated input builds: two cities against ten customers, a thousand orders not. */
    @Test
    void hashesTheSmallerEstimatedInputOfEveryJoin() {
        List<JoinOrder.Step> steps = JoinOrder.of(JoinMode.OPTIMIZED, SCHEMA, STATS, JOINS).steps();

        assertTrue(steps.get(0).tableBuilds());
        assertFalse(steps.get(1).tableBuilds());
    }

    /** Week 10's plan, where the intermediate result always builds, however small the new table is. */
    @Test
    void hashesTheIntermediateResultUnderTheSyntaxFlag() {
        List<JoinOrder.Step> steps = JoinOrder.of(JoinMode.SYNTAX, SCHEMA, STATS, JOINS).steps();

        assertEquals(List.of(false, false), steps.stream().map(JoinOrder.Step::tableBuilds).toList());
    }

    /** A single table is an order of one, and no join is estimated for it. */
    @Test
    void plansASingleTableAsItself() {
        JoinOrder order = JoinOrder.of(JoinMode.OPTIMIZED, SCHEMA, STATS.subList(0, 1), List.of());

        assertEquals(0, order.firstTable());
        assertEquals(List.of(), order.steps());
    }

    /**
     * A table no predicate connects would be a cross product, and no order avoids it: the greedy loop
     * only ever looks at predicates, so an unreachable table ends the search rather than being joined.
     */
    @Test
    void refusesToPlanACrossProduct() {
        assertThrows(IllegalArgumentException.class, () ->
                JoinOrder.of(JoinMode.OPTIMIZED, SCHEMA, STATS, JOINS.subList(0, 1)));
        assertThrows(IllegalArgumentException.class, () ->
                JoinOrder.of(JoinMode.OPTIMIZED, SCHEMA, STATS, List.of()));
        assertThrows(IllegalArgumentException.class, () ->
                JoinOrder.of(JoinMode.SYNTAX, SCHEMA, STATS, JOINS.subList(0, 1)));
    }

    /** The join graph is a tree, so a second predicate between two tables has nowhere to go. */
    @Test
    void refusesAPredicateTheOrderHasNoPlaceFor() {
        List<JoinPredicate> twice = List.of(new JoinPredicate("o_custkey", "c_custkey"),
                new JoinPredicate("o_orderkey", "c_custkey"));

        for (JoinMode mode : JoinMode.values()) {
            assertThrows(IllegalArgumentException.class, () ->
                    JoinOrder.of(mode, SCHEMA, STATS.subList(0, 2), twice));
        }
    }

    private static List<String> names(JoinOrder order) {
        return order.tables().stream().map(table -> SCHEMA.tableNames().get(table)).toList();
    }
}

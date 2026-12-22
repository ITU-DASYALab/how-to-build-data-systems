package dk.itu.datasys.execution;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import dk.itu.datasys.TestTables;
import dk.itu.datasys.frontend.JoinPredicate;
import dk.itu.datasys.frontend.Predicate;
import dk.itu.datasys.frontend.SelectStatement;
import dk.itu.datasys.storage.Comparison;
import dk.itu.datasys.storage.ScanStats;
import dk.itu.datasys.storage.Snapshot;
import dk.itu.datasys.storage.StorageEngine;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Two rows per partition over sorted data, so the four partitions of trips_sorted.csv cover the
 * distances 12/31, 88/95, 140/187, and 210/299. A predicate then rules most of them out.
 *
 * <p>The join tests use the four tables of the testbed, also at two rows per partition: orders and
 * customers get two partitions each, products and cities one. The tests of the plan's shape run
 * under {@link JoinMode#SYNTAX}, which is the FROM-list order of week 10 and the only order that can
 * be predicted without doing the estimator's arithmetic; the tests below them are about the order
 * the statistics choose instead.
 */
class PlannerTest {

    @Test
    void keepsOnlyThePartitionsThatCanHoldAMatch(@TempDir Path directory) {
        Plan plan = plan(directory, new Predicate("distance", Comparison.GREATER_THAN, 200L));

        assertEquals(new ScanStats(4, 1, 3), plan.scanStats());
        assertEquals(List.of(210L, 299L), distances(plan));
    }

    @Test
    void keepsEveryPartitionWhenEachOfThemCouldMatch(@TempDir Path directory) {
        Plan plan = plan(directory, new Predicate("distance", Comparison.GREATER_THAN, -1L));

        assertEquals(new ScanStats(4, 4, 0), plan.scanStats());
        assertEquals(8, plan.root().rows().size());
    }

    @Test
    void prunesEveryPartitionWhenNoneOfThemCanMatch(@TempDir Path directory) {
        Plan plan = plan(directory, new Predicate("distance", Comparison.EQUALS, 500L));

        assertEquals(new ScanStats(4, 0, 4), plan.scanStats());
        assertEquals(List.of(), plan.root().rows());
    }

    @Test
    void putsAFilterOverTheScanWhenThereIsAWhere(@TempDir Path directory) {
        Plan plan = plan(directory, new Predicate("distance", Comparison.GREATER_THAN, 200L));

        FilterOperator filter = assertInstanceOf(FilterOperator.class, plan.root());
        assertInstanceOf(ScanOperator.class, filter.child());
    }

    /** A partition has to survive every filter, and each of them stacks one operator over the scan. */
    @Test
    void appliesEveryFilterOfAConjunction(@TempDir Path directory) {
        Plan plan = planner(directory).plan(select(
                new Predicate("distance", Comparison.GREATER_THAN, 100L),
                new Predicate("city", Comparison.EQUALS, "Aarhus")));

        assertEquals(new ScanStats(4, 2, 2), plan.scanStats());
        assertEquals(List.of(187L), distances(plan));
        FilterOperator filter = assertInstanceOf(FilterOperator.class, plan.root());
        assertInstanceOf(FilterOperator.class, filter.child());
    }

    @Test
    void plansABareScanOverEveryPartitionWithoutAWhere(@TempDir Path directory) {
        Plan plan = planner(directory).plan(select());

        assertInstanceOf(ScanOperator.class, plan.root());
        assertEquals(new ScanStats(4, 4, 0), plan.scanStats());
        assertEquals(8, plan.root().rows().size());
    }

    /** The version is pinned while the plan is built: one CREATE and one COPY make it 1. */
    @Test
    void pinsTheVersionItPlannedAgainst(@TempDir Path directory) {
        assertEquals(List.of(1), planner(directory).plan(select()).versions());
    }

    /**
     * The same call a DELETE makes: the partitions it returns are the ones a select reads and the ones
     * a delete rewrites, and the ones it leaves out are pruned and carried over respectively.
     */
    @Test
    void namesTheSamePartitionsToASelectAndToADelete(@TempDir Path directory) {
        StorageEngine engine = TestTables.loaded(directory, "trips_sorted.csv", 2);
        Planner planner = new Planner(engine);
        Snapshot snapshot = engine.snapshot("trips");

        assertEquals(List.of(3), planner.partitionsToRead(snapshot,
                List.of(new Predicate("distance", Comparison.GREATER_THAN, 250L))));
        assertEquals(List.of(0, 1, 2, 3), planner.partitionsToRead(snapshot, List.of()));
        assertEquals(List.of(), planner.partitionsToRead(snapshot,
                List.of(new Predicate("distance", Comparison.EQUALS, 500L))));
    }

    @Test
    void rejectsAnUnknownTableColumnOrConstantType(@TempDir Path directory) {
        Planner planner = planner(directory);

        assertThrows(IllegalArgumentException.class,
                () -> planner.plan(new SelectStatement(List.of("routes"), List.of(), List.of())));
        assertThrows(IllegalArgumentException.class,
                () -> planner.plan(select(new Predicate("duration", Comparison.EQUALS, 12L))));
        assertThrows(IllegalArgumentException.class,
                () -> planner.plan(select(new Predicate("distance", Comparison.EQUALS, "12"))));
    }

    /**
     * Three tables are two joins, folded left to right: orders and customers first, and that result
     * builds the hash table the products scan probes.
     */
    @Test
    void foldsAThreeTableQueryIntoALeftDeepChainOfHashJoins(@TempDir Path directory) {
        Plan plan = new Planner(TestTables.joinTestbed(directory, 2), JoinMode.SYNTAX)
                .plan(ordersCustomersProducts(List.of()));

        assertEquals(List.of("orders", "customers", "products"), plan.joinOrder());
        HashJoinOperator top = assertInstanceOf(HashJoinOperator.class, plan.root());
        assertInstanceOf(ScanOperator.class, top.probe());
        HashJoinOperator bottom = assertInstanceOf(HashJoinOperator.class, top.build());
        assertInstanceOf(ScanOperator.class, bottom.build());
        assertInstanceOf(ScanOperator.class, bottom.probe());
    }

    /** One row per order, with the columns of the three tables in FROM-list order. */
    @Test
    void joinsOnTheColumnsTheJoinPredicatesName(@TempDir Path directory) {
        Plan plan = new Planner(TestTables.joinTestbed(directory, 2))
                .plan(ordersCustomersProducts(List.of()));

        List<Object[]> rows = plan.root().rows();
        assertEquals(4, rows.size());
        assertArrayEquals(new Object[] {100L, 1L, 10L, 1L, 1L, "Alice", "Copenhagen", 10L, "Bike", 2999.0},
                rows.getFirst());
    }

    /**
     * A filter sits below the join it feeds, on the table it names, and prunes that table's partitions
     * on its own: customers keeps one of its two partitions, orders and products all of theirs.
     */
    @Test
    void pushesAFilterBelowTheJoinAndPrunesTheTableItNames(@TempDir Path directory) {
        Plan plan = new Planner(TestTables.joinTestbed(directory, 2), JoinMode.SYNTAX)
                .plan(ordersCustomersProducts(List.of(new Predicate("c_custkey", Comparison.EQUALS, 3L))));

        assertEquals(new ScanStats(5, 4, 1), plan.scanStats());
        HashJoinOperator bottom = assertInstanceOf(HashJoinOperator.class,
                assertInstanceOf(HashJoinOperator.class, plan.root()).build());
        assertInstanceOf(FilterOperator.class, bottom.probe());
        assertEquals(1, plan.root().rows().size());
    }

    /** One snapshot per table, each pinned at statement start: one CREATE and one COPY make each 1. */
    @Test
    void pinsOneVersionPerTableOfTheFromList(@TempDir Path directory) {
        Plan plan = new Planner(TestTables.joinTestbed(directory, 2))
                .plan(ordersCustomersProducts(List.of()));

        assertEquals(List.of(1, 1, 1), plan.versions());
    }

    /** A table no predicate connects would be a cross product, which the planner refuses to build. */
    @Test
    void rejectsAFromListNoJoinPredicateConnects(@TempDir Path directory) {
        Planner planner = new Planner(TestTables.joinTestbed(directory, 2));

        assertThrows(IllegalArgumentException.class, () -> planner.plan(new SelectStatement(
                List.of("orders", "customers"), List.of(), List.of())));
        // products is connected to nothing before it: the customers join names orders only
        assertThrows(IllegalArgumentException.class, () -> planner.plan(new SelectStatement(
                List.of("orders", "customers", "products"), List.of(),
                List.of(new JoinPredicate("o_custkey", "c_custkey")))));
    }

    /** One connecting predicate per new table is this week's restriction, and a second is an error. */
    @Test
    void rejectsASecondPredicateConnectingTheSameTable(@TempDir Path directory) {
        Planner planner = new Planner(TestTables.joinTestbed(directory, 2));

        assertThrows(IllegalArgumentException.class, () -> planner.plan(new SelectStatement(
                List.of("orders", "customers"), List.of(),
                List.of(new JoinPredicate("o_custkey", "c_custkey"),
                        new JoinPredicate("o_orderkey", "c_custkey")))));
    }

    /**
     * The estimator expects orders and products to produce four rows and orders and customers six, so
     * the plan starts with products even though customers comes first in the FROM list.
     */
    @Test
    void joinsInTheOrderTheStatisticsChooseRatherThanTheFromListOrder(@TempDir Path directory) {
        Plan plan = new Planner(TestTables.joinTestbed(directory, 2))
                .plan(ordersCustomersProducts(List.of()));

        assertEquals(List.of("orders", "products", "customers"), plan.joinOrder());
        HashJoinOperator top = assertInstanceOf(HashJoinOperator.class,
                assertInstanceOf(ProjectOperator.class, plan.root()).child());
        assertEquals(6, top.estRows());
        assertEquals(4, assertInstanceOf(HashJoinOperator.class, top.probe()).estRows());
    }

    /** Three customers against four orders: the smaller input is the one hashed, and it is drainable. */
    @Test
    void hashesTheSmallerOfTheTwoInputs(@TempDir Path directory) {
        Plan plan = new Planner(TestTables.joinTestbed(directory, 2)).plan(new SelectStatement(
                List.of("orders", "customers"), List.of(),
                List.of(new JoinPredicate("o_custkey", "c_custkey"))));

        HashJoinOperator join = assertInstanceOf(HashJoinOperator.class,
                assertInstanceOf(ProjectOperator.class, plan.root()).child());
        assertEquals(3, join.build().rows().size());
        assertEquals(4, join.probe().rows().size());
    }

    /**
     * The metamorphic property the whole reordering rests on: the plans differ, the rows do not. The
     * columns are compared position by position, so a plan that emitted them in its own order would
     * fail here rather than in DuckDB.
     */
    @Test
    void returnsTheSameRowsInFromListColumnOrderUnderBothOrders(@TempDir Path directory) {
        StorageEngine engine = TestTables.joinTestbed(directory, 2);
        SelectStatement select = ordersCustomersProducts(List.of());

        Plan optimized = new Planner(engine, JoinMode.OPTIMIZED).plan(select);
        Plan syntax = new Planner(engine, JoinMode.SYNTAX).plan(select);

        assertNotEquals(syntax.joinOrder(), optimized.joinOrder());
        assertEquals(sortedCsv(syntax.root().rows()), sortedCsv(optimized.root().rows()));
    }

    /** A plan that built its row in FROM-list order needs no projection over it. */
    @Test
    void leavesOutTheProjectionWhenTheColumnsAreAlreadyInOrder(@TempDir Path directory) {
        Plan plan = new Planner(TestTables.joinTestbed(directory, 2), JoinMode.SYNTAX)
                .plan(ordersCustomersProducts(List.of()));

        assertInstanceOf(HashJoinOperator.class, plan.root());
    }

    /** The rows as the front door would print them, sorted, which is how DuckDB's are compared too. */
    private static List<String> sortedCsv(List<Object[]> rows) {
        return rows.stream().map(Executor::toCsv).sorted().toList();
    }

    /** The testbed's three-table query, with whatever filters the test adds to it. */
    private static SelectStatement ordersCustomersProducts(List<Predicate> filters) {
        return new SelectStatement(List.of("orders", "customers", "products"), filters,
                List.of(new JoinPredicate("o_custkey", "c_custkey"),
                        new JoinPredicate("o_prodkey", "p_prodkey")));
    }

    private static Plan plan(Path directory, Predicate where) {
        return planner(directory).plan(select(where));
    }

    private static SelectStatement select(Predicate... filters) {
        return new SelectStatement(List.of("trips"), List.of(filters), List.of());
    }

    private static Planner planner(Path directory) {
        return new Planner(TestTables.loaded(directory, "trips_sorted.csv", 2));
    }

    private static List<Object> distances(Plan plan) {
        return plan.root().rows().stream().map(row -> row[1]).toList();
    }
}

package dk.itu.datasys.execution;

import static org.junit.jupiter.api.Assertions.assertEquals;

import dk.itu.datasys.frontend.Predicate;
import dk.itu.datasys.storage.Comparison;
import dk.itu.datasys.storage.TableStats;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * The formulas on statistics written by hand. Nothing here opens a file, which is the point of an
 * estimator that is a function of catalog numbers alone.
 */
class EstimatorTest {

    /** 1000 orders over 50 customers: an equality on custkey keeps one customer's worth of them. */
    @Test
    void keepsOneValuesWorthOfRowsForAnEquality() {
        assertEquals(20, Estimator.filter(1000, 50, Comparison.EQUALS));
        assertEquals(1000, Estimator.filter(1000, 1, Comparison.EQUALS));
    }

    /** Selinger's 1/3 for a comparison the statistics cannot answer. */
    @Test
    void keepsAThirdOfTheRowsForAnInequality() {
        assertEquals(333, Estimator.filter(1000, 50, Comparison.LESS_THAN));
        assertEquals(333, Estimator.filter(1000, 50, Comparison.GREATER_THAN));
    }

    /** An estimate is a whole number of rows and does not fall to zero while rows are left. */
    @Test
    void roundsToWholeRowsAndStopsAtOne() {
        assertEquals(1, Estimator.filter(2, 50, Comparison.EQUALS));
        assertEquals(0, Estimator.filter(0, 50, Comparison.EQUALS));
    }

    /** The base table is the rows of the partitions that survived pruning, filters aside. */
    @Test
    void leavesATableWithoutFiltersAsItIs() {
        TableStats orders = new TableStats(1000, Map.of("o_custkey", 50L));

        assertEquals(orders, Estimator.filtered(orders, List.of()));
    }

    /** Filters compose by multiplication, which is the independence assumption. */
    @Test
    void appliesEveryFilterPushedIntoATable() {
        TableStats orders = new TableStats(1000, Map.of("o_custkey", 50L, "o_quantity", 10L));

        TableStats filtered = Estimator.filtered(orders, List.of(
                new Predicate("o_custkey", Comparison.EQUALS, 7L),
                new Predicate("o_quantity", Comparison.GREATER_THAN, 2L)));

        assertEquals(7, filtered.rows());
        assertEquals(orders.ndvByColumn(), filtered.ndvByColumn());
    }

    /** |R join S| = |R| * |S| / max(ndv), the larger domain dividing. */
    @Test
    void dividesTheProductByTheLargerNumberOfDistinctValues() {
        assertEquals(20, Estimator.join(1000, 1, 50, 1));
        assertEquals(1000, Estimator.join(1000, 50, 10, 50));
        assertEquals(2000, Estimator.join(1000, 100, 10, 50));
    }

    @Test
    void estimatesNoRowsWhenOneSideIsEmpty() {
        assertEquals(0, Estimator.join(1000, 0, 50, 1));
    }
}

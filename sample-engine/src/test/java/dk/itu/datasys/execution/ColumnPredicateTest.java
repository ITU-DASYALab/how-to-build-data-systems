package dk.itu.datasys.execution;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dk.itu.datasys.TestTables;
import dk.itu.datasys.frontend.Predicate;
import dk.itu.datasys.storage.ColumnRange;
import dk.itu.datasys.storage.ColumnType;
import dk.itu.datasys.storage.Comparison;
import org.junit.jupiter.api.Test;

class ColumnPredicateTest {

    @Test
    void resolvesTheColumnToItsPositionAndType() {
        ColumnPredicate predicate =
                ColumnPredicate.of(TestTables.TRIPS, "distance", Comparison.GREATER_THAN, 100L);

        assertEquals(new ColumnPredicate(1, ColumnType.LONG, Comparison.GREATER_THAN, 100L), predicate);
        assertTrue(predicate.matches(new Object[] {"Aarhus", 187L, 301.0}));
        assertFalse(predicate.matches(new Object[] {"Odense", 95L, 120.75}));
    }

    @Test
    void resolvesAWhereClauseOfTheFrontEndToTheSamePredicate() {
        assertEquals(ColumnPredicate.of(TestTables.TRIPS, "distance", Comparison.GREATER_THAN, 100L),
                ColumnPredicate.of(TestTables.TRIPS,
                        new Predicate("distance", Comparison.GREATER_THAN, 100L)));
    }

    @Test
    void answersWhetherAPartitionOfThatRangeCanHoldAMatch() {
        ColumnPredicate predicate =
                ColumnPredicate.of(TestTables.TRIPS, "distance", Comparison.GREATER_THAN, 200L);

        assertTrue(predicate.canMatch(new ColumnRange(210L, 299L)));
        assertFalse(predicate.canMatch(new ColumnRange(12L, 31L)));
    }

    @Test
    void rejectsAnUnknownColumnAndAConstantOfTheWrongType() {
        assertThrows(IllegalArgumentException.class,
                () -> ColumnPredicate.of(TestTables.TRIPS, "duration", Comparison.EQUALS, 12L));
        assertThrows(IllegalArgumentException.class,
                () -> ColumnPredicate.of(TestTables.TRIPS, "distance", Comparison.EQUALS, "12"));
    }
}

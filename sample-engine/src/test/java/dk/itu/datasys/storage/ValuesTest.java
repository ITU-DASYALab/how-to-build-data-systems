package dk.itu.datasys.storage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;

class ValuesTest {

    @Test
    void parsesTextIntoTheJavaTypeOfTheColumn() {
        assertEquals("Odense", Values.parse(ColumnType.STRING, "Odense"));
        assertEquals(12L, Values.parse(ColumnType.LONG, "12"));
        assertEquals(-1L, Values.parse(ColumnType.LONG, "-1"));
        assertEquals(23.5, Values.parse(ColumnType.DOUBLE, "23.5"));
        assertEquals(-0.75, Values.parse(ColumnType.DOUBLE, "-0.75"));
    }

    @Test
    void parsesNumbersWiderThanThirtyTwoBits() {
        assertEquals(Long.MAX_VALUE, Values.parse(ColumnType.LONG, "9223372036854775807"));
        assertEquals(1.0E308, Values.parse(ColumnType.DOUBLE, "1.0E308"));
    }

    @Test
    void formatsValuesSoThatParsingThemBackReturnsTheOriginal() {
        assertEquals("Odense", Values.format("Odense"));
        assertEquals(187L, Values.parse(ColumnType.LONG, Values.format(187L)));
        assertEquals(450.25, Values.parse(ColumnType.DOUBLE, Values.format(450.25)));
    }

    @Test
    void comparesStringsLexicographicallyAndNumbersNumerically() {
        assertTrue(Values.compare(ColumnType.STRING, "Aalborg", "Aarhus") < 0);
        assertTrue(Values.compare(ColumnType.LONG, 95L, 140L) < 0);
        assertTrue(Values.compare(ColumnType.DOUBLE, 340.5, 99.99) > 0);
        assertEquals(0, Values.compare(ColumnType.LONG, 12L, 12L));
    }

    @Test
    void matchesTestsOneValueAgainstThePredicate() {
        assertTrue(Values.matches(ColumnType.LONG, 187L, Comparison.GREATER_THAN, 100L));
        assertFalse(Values.matches(ColumnType.LONG, 88L, Comparison.GREATER_THAN, 100L));
        assertTrue(Values.matches(ColumnType.STRING, "Copenhagen", Comparison.EQUALS, "Copenhagen"));
        assertTrue(Values.matches(ColumnType.DOUBLE, 45.0, Comparison.LESS_THAN, 50.0));
    }

    @Test
    void summarizesMinAndMaxOfSeveralValues() {
        assertEquals(new Catalog.Summary("12", "187", 3),
                Values.summarize(ColumnType.LONG, List.of(12L, 187L, 95L)));
        assertEquals(new Catalog.Summary("Aalborg", "Roskilde", 3),
                Values.summarize(ColumnType.STRING, List.of("Roskilde", "Aalborg", "Odense")));
        assertEquals(new Catalog.Summary("23.5", "301.0", 3),
                Values.summarize(ColumnType.DOUBLE, List.of(301.0, 23.5, 120.75)));
    }

    @Test
    void summarizesASingleValueAsBothMinAndMax() {
        assertEquals(new Catalog.Summary("95", "95", 1), Values.summarize(ColumnType.LONG, List.of(95L)));
    }

    @Test
    void summarizesNegativeValues() {
        assertEquals(new Catalog.Summary("-99", "-3", 3),
                Values.summarize(ColumnType.LONG, List.of(-7L, -3L, -99L)));
    }

    /** The distinct count is exact: a value seen again is a value already counted, of any type. */
    @Test
    void countsEveryDistinctValueOfAPartitionOnce() {
        assertEquals(3, Values.summarize(ColumnType.LONG, List.of(1L, 2L, 1L, 3L, 2L, 1L)).ndv());
        assertEquals(1, Values.summarize(ColumnType.STRING, List.of("Odense", "Odense")).ndv());
        assertEquals(2, Values.summarize(ColumnType.DOUBLE, List.of(23.5, 301.0, 23.5)).ndv());
    }

    @Test
    void prunesAnEqualsPredicateOutsideThePartitionRange() {
        assertFalse(Values.canMatch(ColumnType.STRING, "Aalborg", "Copenhagen", Comparison.EQUALS, "Odense"));
        assertTrue(Values.canMatch(ColumnType.STRING, "Aalborg", "Copenhagen", Comparison.EQUALS, "Aarhus"));
    }

    @Test
    void prunesALessThanPredicateNotAboveTheMinimum() {
        assertFalse(Values.canMatch(ColumnType.LONG, 12L, 31L, Comparison.LESS_THAN, 12L));
        assertTrue(Values.canMatch(ColumnType.LONG, 12L, 31L, Comparison.LESS_THAN, 13L));
    }

    @Test
    void prunesAGreaterThanPredicateNotBelowTheMaximum() {
        assertFalse(Values.canMatch(ColumnType.LONG, 12L, 87L, Comparison.GREATER_THAN, 100L));
        assertTrue(Values.canMatch(ColumnType.DOUBLE, 99.99, 450.25, Comparison.GREATER_THAN, 300.0));
    }
}

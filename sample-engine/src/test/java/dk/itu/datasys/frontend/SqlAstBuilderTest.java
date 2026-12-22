package dk.itu.datasys.frontend;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import dk.itu.datasys.storage.ColumnType;
import dk.itu.datasys.storage.Comparison;
import org.junit.jupiter.api.Test;

class SqlAstBuilderTest {

    @Test
    void readsTypeKeywordsInAnyCasing() {
        assertEquals(ColumnType.STRING, SqlAstBuilder.columnType("STRING"));
        assertEquals(ColumnType.LONG, SqlAstBuilder.columnType("long"));
        assertEquals(ColumnType.DOUBLE, SqlAstBuilder.columnType("Double"));
    }

    @Test
    void mapsEachOperatorSymbolToItsComparison() {
        assertEquals(Comparison.EQUALS, SqlAstBuilder.comparison("="));
        assertEquals(Comparison.LESS_THAN, SqlAstBuilder.comparison("<"));
        assertEquals(Comparison.GREATER_THAN, SqlAstBuilder.comparison(">"));
        assertThrows(IllegalArgumentException.class, () -> SqlAstBuilder.comparison("<="));
    }

    @Test
    void stripsTheQuotesOfAStringLiteral() {
        assertEquals("trips.csv", SqlAstBuilder.unquote("'trips.csv'"));
        assertEquals("", SqlAstBuilder.unquote("''"));
    }
}

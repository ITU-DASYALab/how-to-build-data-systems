package dk.itu.datasys.storage;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Map;
import org.junit.jupiter.api.Test;

/** The merge rule of docs/optimizer-design.md, and what the estimator sees when nobody collected it. */
class TableStatsTest {

    /** The maximum is the lower of the two bounds the partitions allow, and the one we take. */
    @Test
    void mergesPartitionNdvsByTakingTheLargest() {
        assertEquals(900, TableStats.mergeNdv(900, 700));
        assertEquals(900, TableStats.mergeNdv(700, 900));
        assertEquals(5, TableStats.mergeNdv(5, 5));
    }

    /** A partition written before this release reports 0, and an unmeasured partition adds nothing. */
    @Test
    void mergesAPartitionWithoutNdvAsNoInformation() {
        assertEquals(700, TableStats.mergeNdv(0, 700));
        assertEquals(0, TableStats.mergeNdv(0, 0));
    }

    @Test
    void reportsTheNdvOfAColumnItHas() {
        assertEquals(50, new TableStats(1000, Map.of("custkey", 50L)).ndv("custkey"));
    }

    /** No column has more distinct values than the rows they were counted over. */
    @Test
    void clampsAnNdvToTheRowsItWasCountedOver() {
        assertEquals(4, new TableStats(4, Map.of("custkey", 50L)).ndv("custkey"));
    }

    /** Without a statistic the column is assumed unique, which is the largest it could be. */
    @Test
    void substitutesTheRowCountForAColumnWithoutAnNdv() {
        assertEquals(1000, new TableStats(1000, Map.of("custkey", 0L)).ndv("custkey"));
        assertEquals(1000, new TableStats(1000, Map.of()).ndv("name"));
    }

    @Test
    void reportsNothingDistinctInATableWithoutRows() {
        assertEquals(0, new TableStats(0, Map.of()).ndv("custkey"));
    }
}

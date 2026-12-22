package dk.itu.datasys.storage;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import org.junit.jupiter.api.Test;

class StorageEngineTest {

    private static final List<Object[]> FIVE_ROWS = List.of(
            new Object[] {1L}, new Object[] {2L}, new Object[] {3L}, new Object[] {4L}, new Object[] {5L});

    @Test
    void splitsRowsIntoGroupsOfAtMostTheGivenSize() {
        assertEquals(List.of(2, 2, 1), sizes(StorageEngine.chunk(FIVE_ROWS, 2)));
        assertEquals(List.of(5), sizes(StorageEngine.chunk(FIVE_ROWS, 1024)));
        assertEquals(List.of(1, 1, 1, 1, 1), sizes(StorageEngine.chunk(FIVE_ROWS, 1)));
    }

    /** A COPY of an empty file writes no partition, which is what keeps the summaries defined. */
    @Test
    void makesNoGroupAtAllFromNoRows() {
        assertEquals(List.of(), StorageEngine.chunk(List.of(), 2));
    }

    private static List<Integer> sizes(List<List<Object[]>> groups) {
        return groups.stream().map(List::size).toList();
    }
}

package dk.itu.datasys.frontend;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import dk.itu.datasys.storage.ColumnSpec;
import dk.itu.datasys.storage.ColumnType;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Two tables of three columns each, so the joined row has six columns: orders at 0 to 2 and customers
 * at 3 to 5.
 */
class JoinedSchemaTest {

    private static final JoinedSchema ORDERS_AND_CUSTOMERS = new JoinedSchema(
            List.of("orders", "customers"),
            List.of(
                    List.of(new ColumnSpec("o_orderkey", ColumnType.LONG),
                            new ColumnSpec("o_custkey", ColumnType.LONG),
                            new ColumnSpec("o_quantity", ColumnType.LONG)),
                    List.of(new ColumnSpec("c_custkey", ColumnType.LONG),
                            new ColumnSpec("c_name", ColumnType.STRING),
                            new ColumnSpec("c_city", ColumnType.STRING))));

    @Test
    void findsTheTableThatOwnsAColumn() {
        assertEquals(0, ORDERS_AND_CUSTOMERS.resolve("o_custkey").table());
        assertEquals(1, ORDERS_AND_CUSTOMERS.resolve("c_city").table());
    }

    /** The index in the table is what the probe side of a join reads, the other what the build side does. */
    @Test
    void placesAColumnInItsTableAndInTheJoinedRow() {
        JoinedSchema.Column custkey = ORDERS_AND_CUSTOMERS.resolve("c_custkey");

        assertEquals(0, custkey.indexInTable());
        assertEquals(3, custkey.indexInRow());
        assertEquals(new ColumnSpec("c_custkey", ColumnType.LONG), custkey.spec());
    }

    /** The first table's columns sit at the same index in the table and in the joined row. */
    @Test
    void leavesTheFirstTablesColumnsWhereTheyAre() {
        assertEquals(2, ORDERS_AND_CUSTOMERS.resolve("o_quantity").indexInTable());
        assertEquals(2, ORDERS_AND_CUSTOMERS.resolve("o_quantity").indexInRow());
    }

    @Test
    void rejectsAColumnNoTableHas() {
        assertThrows(IllegalArgumentException.class, () -> ORDERS_AND_CUSTOMERS.resolve("custkey"));
    }

    @Test
    void rejectsAColumnTwoTablesShare() {
        JoinedSchema shared = new JoinedSchema(List.of("left", "right"),
                List.of(List.of(new ColumnSpec("id", ColumnType.LONG)),
                        List.of(new ColumnSpec("id", ColumnType.LONG))));

        assertThrows(IllegalArgumentException.class, () -> shared.resolve("id"));
    }

    /** Without aliases the same table twice would make every one of its columns ambiguous. */
    @Test
    void rejectsAFromListThatNamesATableTwice() {
        List<ColumnSpec> trips = List.of(new ColumnSpec("city", ColumnType.STRING));

        assertThrows(IllegalArgumentException.class,
                () -> new JoinedSchema(List.of("trips", "trips"), List.of(trips, trips)));
    }
}

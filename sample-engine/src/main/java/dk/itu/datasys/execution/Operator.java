package dk.itu.datasys.execution;

import java.util.ArrayList;
import java.util.List;

/**
 * One step of a running query, in the Volcano model: open it, pull rows one at a time until it says
 * it has none left, close it. An operator pulls from its children, so draining the root of a plan
 * drains the whole tree, one row at a time and without materializing anything in between.
 */
public interface Operator {

    /** Prepares the operator to produce rows. Called once, before the first {@link #next()}. */
    void open();

    /** The next row in schema column order, or null when the operator is exhausted. */
    Object[] next();

    /** Releases what the operator held and writes its summary log line. */
    void close();

    /** Runs the operator to exhaustion and collects its rows, for callers that want them all. */
    default List<Object[]> rows() {
        List<Object[]> rows = new ArrayList<>();
        open();
        try {
            for (Object[] row = next(); row != null; row = next()) {
                rows.add(row);
            }
        } finally {
            close();
        }
        return rows;
    }
}

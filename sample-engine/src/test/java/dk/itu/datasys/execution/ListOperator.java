package dk.itu.datasys.execution;

import java.util.Collections;
import java.util.Iterator;
import java.util.List;

/**
 * An operator that serves the rows it was given. It stands in for a scan so that the operators above
 * it can be tested on their own, without a table, a data file, or a plan.
 */
final class ListOperator implements Operator {

    private final List<Object[]> rows;

    private Iterator<Object[]> remaining = Collections.emptyIterator();
    private boolean closed;

    ListOperator(List<Object[]> rows) {
        this.rows = rows;
    }

    @Override
    public void open() {
        remaining = rows.iterator();
    }

    @Override
    public Object[] next() {
        return remaining.hasNext() ? remaining.next() : null;
    }

    @Override
    public void close() {
        closed = true;
    }

    /** Whether the operator above it closed it, which a well-behaved pipeline does exactly once. */
    boolean closed() {
        return closed;
    }
}

package dk.itu.datasys.execution;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Pulls rows from its child and passes on those that satisfy the predicate, with the comparison
 * semantics of week 2. The rowsIn and rowsOut it writes on close are how the selectivity of a query
 * shows up in the log, next to the partitions the planner had already ruled out.
 */
public final class FilterOperator implements Operator {

    private static final Logger LOGGER = LoggerFactory.getLogger(FilterOperator.class);

    private final Operator child;
    private final ColumnPredicate predicate;

    private int rowsIn;
    private int rowsOut;

    public FilterOperator(Operator child, ColumnPredicate predicate) {
        this.child = child;
        this.predicate = predicate;
    }

    /** The operator it pulls from, which is what makes the shape of a plan visible from outside. */
    public Operator child() {
        return child;
    }

    @Override
    public void open() {
        rowsIn = 0;
        rowsOut = 0;
        child.open();
    }

    /** Pulls until a row passes, so a filter that lets nothing through drains its child once. */
    @Override
    public Object[] next() {
        Object[] row = child.next();
        while (row != null) {
            rowsIn++;
            if (predicate.matches(row)) {
                rowsOut++;
                return row;
            }
            row = child.next();
        }
        return null;
    }

    @Override
    public void close() {
        child.close();
        LOGGER.debug("rowsIn={} rowsOut={}", rowsIn, rowsOut);
    }
}

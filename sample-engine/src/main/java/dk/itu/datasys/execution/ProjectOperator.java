package dk.itu.datasys.execution;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Emits the columns of its child's rows in another order. A reordered plan builds its rows in the
 * order the joins happened, and {@code SELECT *} must not expose that: its columns are the tables of
 * the FROM list, in FROM-list order, whatever the planner did underneath. This is the one operator
 * that knows the difference, and the planner leaves it out when the plan built the row in that order
 * anyway.
 */
public final class ProjectOperator implements Operator {

    private static final Logger LOGGER = LoggerFactory.getLogger(ProjectOperator.class);

    private final Operator child;

    /** For each output column, the column of the child's row it is taken from. */
    private final int[] columns;

    private int rowsOut;

    public ProjectOperator(Operator child, int[] columns) {
        this.child = child;
        this.columns = columns.clone();
    }

    /** The operator it pulls from, which is what makes the shape of a plan visible from outside. */
    public Operator child() {
        return child;
    }

    @Override
    public void open() {
        rowsOut = 0;
        child.open();
    }

    @Override
    public Object[] next() {
        Object[] row = child.next();
        if (row == null) {
            return null;
        }
        rowsOut++;
        Object[] projected = new Object[columns.length];
        for (int i = 0; i < columns.length; i++) {
            projected[i] = row[columns[i]];
        }
        return projected;
    }

    @Override
    public void close() {
        child.close();
        LOGGER.debug("columns={} rowsOut={}", columns.length, rowsOut);
    }
}

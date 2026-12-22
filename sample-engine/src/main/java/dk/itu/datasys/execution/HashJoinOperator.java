package dk.itu.datasys.execution;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Inner equi-join: builds a hash table from the build child, streams the probe child. Opening it
 * drains the build side into main memory, which is the one place in the engine where a whole input
 * has to fit; every row after that is answered by one lookup.
 *
 * <p>A key maps to a list of rows, because keys repeat on both sides: a probe row that matches k
 * build rows produces k output rows, so the operator keeps a cursor into the current match list
 * between calls to {@link #next()}. A row without a partner on the other side is dropped, this being
 * an inner join.
 *
 * <p>The operator carries the estimate it was planned with, so that {@link #close()} writes the
 * number the planner expected next to the number the join produced. One line with both is what makes
 * the estimate error of a statement recoverable from the log, which is Part 3's core metric. The
 * same line reports the size of the hash table, the number of keys the build rows collapsed into: a
 * rowsBuild far above keys is a skewed join key, which is where these estimates go wrong.
 */
public final class HashJoinOperator implements Operator {

    private static final Logger LOGGER = LoggerFactory.getLogger(HashJoinOperator.class);

    private final Operator build;
    private final Operator probe;
    private final int buildKey;
    private final int probeKey;

    /** The tables this join has joined once it has run, and the rows the planner expected of it. */
    private final String tables;
    private final long estRows;

    /** The build side by key, filled by open() and read by every next(). */
    private final Map<Object, List<Object[]>> buildRows = new HashMap<>();

    /** The probe row being answered and how far its match list has been emitted. */
    private Object[] probeRow;
    private List<Object[]> matches = List.of();
    private int nextMatch;

    private int rowsBuild;
    private int rowsProbe;
    private int rowsOut;

    public HashJoinOperator(Operator build, Operator probe, int buildKey, int probeKey,
            String tables, long estRows) {
        this.build = build;
        this.probe = probe;
        this.buildKey = buildKey;
        this.probeKey = probeKey;
        this.tables = tables;
        this.estRows = estRows;
    }

    /** The side that is hashed, which is the smaller of the two by the planner's estimate. */
    public Operator build() {
        return build;
    }

    /** The side that is streamed, which is the larger of the two by the planner's estimate. */
    public Operator probe() {
        return probe;
    }

    /** The rows the planner expected this join to produce, which its log line reports. */
    public long estRows() {
        return estRows;
    }

    /** Drains the build child into the hash table, so that next() only ever looks a key up. */
    @Override
    public void open() {
        rowsBuild = 0;
        rowsProbe = 0;
        rowsOut = 0;
        buildRows.clear();
        matches = List.of();
        nextMatch = 0;
        build.open();
        probe.open();
        for (Object[] row = build.next(); row != null; row = build.next()) {
            rowsBuild++;
            buildRows.computeIfAbsent(row[buildKey], key -> new ArrayList<>()).add(row);
        }
    }

    /**
     * The next output row. The loop pulls probe rows until one of them has a match left to emit, which
     * is what skips the probe rows with no partner, and the cursor is what emits the others one by one.
     */
    @Override
    public Object[] next() {
        while (nextMatch == matches.size()) {
            probeRow = probe.next();
            if (probeRow == null) {
                return null;
            }
            rowsProbe++;
            matches = buildRows.getOrDefault(probeRow[probeKey], List.of());
            nextMatch = 0;
        }
        rowsOut++;
        return concat(matches.get(nextMatch++), probeRow);
    }

    @Override
    public void close() {
        build.close();
        probe.close();
        // Logged before the hash table is dropped, because keys is its size
        LOGGER.debug("tables={} estRows={} rowsBuild={} keys={} rowsProbe={} rowsOut={}",
                tables, estRows, rowsBuild, buildRows.size(), rowsProbe, rowsOut);
        buildRows.clear();
    }

    /** One output row: the build row's columns followed by the probe row's columns. */
    static Object[] concat(Object[] build, Object[] probe) {
        Object[] joined = new Object[build.length + probe.length];
        System.arraycopy(build, 0, joined, 0, build.length);
        System.arraycopy(probe, 0, joined, build.length, probe.length);
        return joined;
    }
}

package dk.itu.datasys.execution;

import dk.itu.datasys.frontend.JoinedSchema;
import dk.itu.datasys.frontend.Predicate;
import dk.itu.datasys.frontend.SelectStatement;
import dk.itu.datasys.storage.ColumnRange;
import dk.itu.datasys.storage.ScanStats;
import dk.itu.datasys.storage.Snapshot;
import dk.itu.datasys.storage.StorageEngine;
import dk.itu.datasys.storage.TableStats;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.stream.IntStream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Turns a query into an operator tree. What the planner decides, it decides from metadata alone:
 * whether a partition can hold a matching row follows from its min and max summaries and never from
 * its column data, and how many rows a join will produce follows from row counts and NDVs, so both
 * decisions are made here, before a single data file is opened. The scan then receives a fixed list
 * of partitions, the filter a plain row test, and the join the estimate it was planned with.
 *
 * <p>A query over several tables becomes one pipeline per table, each with its own snapshot, its own
 * pruning, and its own filters. {@link JoinOrder} then says in which order to fold them together and
 * which side of each join builds, and this class is what builds it: the FROM list is no longer the
 * plan, and under {@link JoinMode#SYNTAX} it is again, which is how week 12 forces an order.
 *
 * <p>Both statements that read a table come through {@link #partitionsToRead}: a select reads the
 * partitions it returns and prunes the rest, a delete rewrites them and carries the rest over. The
 * two are the same decision seen from opposite sides, so they are one method.
 */
public final class Planner {

    private static final Logger LOGGER = LoggerFactory.getLogger(Planner.class);

    private final StorageEngine engine;
    private final JoinMode joinMode;

    /** A planner that orders joins from the statistics, which is what the engine does by default. */
    public Planner(StorageEngine engine) {
        this(engine, JoinMode.OPTIMIZED);
    }

    public Planner(StorageEngine engine, JoinMode joinMode) {
        this.engine = engine;
        this.joinMode = joinMode;
    }

    /**
     * The plan of a bound SELECT. Every table is pinned to the newest committed version of itself
     * when the plan is built, so the whole statement reads one state per table however long it runs,
     * and the statistics it is planned from are those of the partitions that version leaves to read.
     */
    public Plan plan(SelectStatement select) {
        JoinedSchema joined = JoinedSchema.of(engine, select.tableNames());
        List<Operator> pipelines = new ArrayList<>();
        List<TableStats> stats = new ArrayList<>();
        List<Integer> versions = new ArrayList<>();
        int partitionsTotal = 0;
        int partitionsRead = 0;
        for (int table = 0; table < select.tableNames().size(); table++) {
            Snapshot snapshot = engine.snapshot(select.tableNames().get(table));
            List<Predicate> filters = filtersOn(joined, select.filters(), table);
            List<Integer> partitions = partitionsToRead(snapshot, filters);
            pipelines.add(pipeline(snapshot, partitions, filters));
            stats.add(Estimator.filtered(engine.statistics(snapshot, partitions), filters));
            versions.add(snapshot.version());
            partitionsTotal += snapshot.partitionCount();
            partitionsRead += partitions.size();
        }
        JoinOrder order = JoinOrder.of(joinMode, joined, stats, select.joins());
        ScanStats scanStats = new ScanStats(partitionsTotal, partitionsRead, partitionsTotal - partitionsRead);
        return new Plan(tree(joined, order, pipelines), scanStats, List.copyOf(versions),
                order.tables().stream().map(table -> joined.tableNames().get(table)).toList());
    }

    /**
     * The partitions of the snapshot that may hold a row every filter matches, by number. Without a
     * filter that is all of them. The log line names the decision as the select sees it: READ is the
     * partition a delete rewrites, PRUNED the one it carries over untouched. A partition needs to
     * survive every filter, so one PRUNED verdict is enough to leave it out.
     */
    public List<Integer> partitionsToRead(Snapshot snapshot, List<Predicate> filters) {
        boolean[] read = new boolean[snapshot.partitionCount()];
        Arrays.fill(read, true);
        for (Predicate filter : filters) {
            ColumnPredicate resolved = resolve(snapshot, filter);
            List<ColumnRange> ranges = engine.columnRanges(snapshot, filter.columnName());
            for (int number = 0; number < ranges.size(); number++) {
                ColumnRange range = ranges.get(number);
                boolean canMatch = resolved.canMatch(range);
                LOGGER.debug("table={} column={} comparison={} const={} partition={} min={} max={} decision={}",
                        snapshot.tableName(), filter.columnName(), filter.comparison(), filter.constant(),
                        number, range.min(), range.max(), canMatch ? "READ" : "PRUNED");
                read[number] &= canMatch;
            }
        }
        List<Integer> surviving = new ArrayList<>();
        for (int number = 0; number < read.length; number++) {
            if (read[number]) {
                surviving.add(number);
            }
        }
        return surviving;
    }

    /** One table's pipeline: a scan of the partitions that survived pruning, under its own filters. */
    private Operator pipeline(Snapshot snapshot, List<Integer> partitions, List<Predicate> filters) {
        Operator operator = new ScanOperator(engine, snapshot, partitions);
        for (Predicate filter : filters) {
            operator = new FilterOperator(operator, resolve(snapshot, filter));
        }
        return operator;
    }

    /**
     * The tree of a chosen order: the pipelines folded into hash joins, one per step, with a
     * projection on top if the row did not come out in FROM-list order.
     *
     * <p>The layout is the list the whole method turns on: the tables in the order their columns sit
     * in the row an operator produces. A join emits the build side's columns and then the probe
     * side's, so a step whose entering table builds puts that table's columns in front of everything
     * joined so far, and both the key of the next join and the projection at the end are read off the
     * layout rather than off the FROM list.
     */
    private Operator tree(JoinedSchema joined, JoinOrder order, List<Operator> pipelines) {
        List<Integer> layout = new ArrayList<>(List.of(order.firstTable()));
        List<String> names = new ArrayList<>(List.of(joined.tableNames().get(order.firstTable())));
        Operator root = pipelines.get(order.firstTable());
        for (JoinOrder.Step step : order.steps()) {
            JoinedSchema.Column left = joined.resolve(step.predicate().leftColumn());
            JoinedSchema.Column right = joined.resolve(step.predicate().rightColumn());
            JoinedSchema.Column inTable = left.table() == step.table() ? left : right;
            JoinedSchema.Column inPlan = left.table() == step.table() ? right : left;
            int planKey = offsets(joined, layout)[inPlan.table()] + inPlan.indexInTable();
            Operator table = pipelines.get(step.table());
            names.add(joined.tableNames().get(step.table()));
            String tables = String.join(";", names);
            root = step.tableBuilds()
                    ? new HashJoinOperator(table, root, inTable.indexInTable(), planKey, tables, step.estRows())
                    : new HashJoinOperator(root, table, planKey, inTable.indexInTable(), tables, step.estRows());
            // The build side's columns come out first, so a table that builds joins the row in front
            if (step.tableBuilds()) {
                layout.addFirst(step.table());
            } else {
                layout.addLast(step.table());
            }
        }
        return project(joined, layout, root);
    }

    /**
     * Puts the columns back into FROM-list order, which is where a reordered plan stops being visible
     * from outside. A plan that built the row in that order already needs no operator at all, which
     * is every plan of a single table and every plan the FROM-list order produced.
     */
    private static Operator project(JoinedSchema joined, List<Integer> layout, Operator root) {
        if (layout.equals(IntStream.range(0, layout.size()).boxed().toList())) {
            return root;
        }
        int[] offsets = offsets(joined, layout);
        List<Integer> columns = new ArrayList<>();
        for (int table = 0; table < joined.tableNames().size(); table++) {
            for (int index = 0; index < joined.schemas().get(table).size(); index++) {
                columns.add(offsets[table] + index);
            }
        }
        return new ProjectOperator(root, columns.stream().mapToInt(Integer::intValue).toArray());
    }

    /**
     * Where each table's columns start in the row a plan with this layout produces, by table number.
     * The layout is the part of the FROM list the plan has joined so far, which is why the array is
     * as long as the FROM list and not as long as the layout.
     */
    private static int[] offsets(JoinedSchema joined, List<Integer> layout) {
        int[] offsets = new int[joined.tableNames().size()];
        int start = 0;
        for (int table : layout) {
            offsets[table] = start;
            start += joined.schemas().get(table).size();
        }
        return offsets;
    }

    /** The filters of the query that name a column of this table, which are the ones pushed into it. */
    private static List<Predicate> filtersOn(JoinedSchema joined, List<Predicate> filters, int table) {
        return filters.stream().filter(filter -> joined.resolve(filter.columnName()).table() == table).toList();
    }

    private ColumnPredicate resolve(Snapshot snapshot, Predicate filter) {
        return ColumnPredicate.of(engine.schema(snapshot.tableName()), filter);
    }
}

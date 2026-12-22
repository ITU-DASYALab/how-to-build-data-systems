package dk.itu.datasys.execution;

import dk.itu.datasys.frontend.JoinPredicate;
import dk.itu.datasys.frontend.JoinedSchema;
import dk.itu.datasys.storage.TableStats;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.IntStream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The order the tables of a FROM list are joined in, and what the estimator expects each join to
 * produce. This is the whole of the optimizer's search, and it looks at no operator and no data
 * file: statistics in, an order out, which is what makes it testable on numbers written by hand.
 *
 * <p>Greedy, smallest estimated intermediate result first. The plan starts from the join the
 * estimator expects to be smallest of all, and then repeatedly adds the table, connected by a
 * predicate to the tables already joined, whose join is expected to be smallest. That is the course
 * heuristic of lecture 10 and Fegaras' Greedy Operator Ordering with cardinality as the only cost.
 * A table that no predicate connects is never added, so a cross product is not something this engine
 * chooses against; it is something it cannot express.
 *
 * <p>Under {@link JoinMode#SYNTAX} the order is the FROM list instead, left to right, which is week
 * 10's plan and the way week 12's benchmark forces an order. The estimates are computed either way,
 * so a forced plan carries its own estimates into the log and can be compared with the chosen one.
 */
public record JoinOrder(int firstTable, List<Step> steps) {

    private static final Logger LOGGER = LoggerFactory.getLogger(JoinOrder.class);

    /**
     * One join: the table that enters the plan, the predicate that connects it to the tables already
     * in it, the rows the estimator expects, and whether the entering table is the side that builds
     * the hash table. The smaller estimated input builds, because the build side is the one the join
     * has to hold in memory.
     */
    public record Step(int table, JoinPredicate predicate, long estRows, boolean tableBuilds) { }

    /** A table that could enter the plan next, through one predicate, at one estimated size. */
    private record Candidate(int table, int predicate, long estRows) { }

    /** The order this mode chooses over these statistics, one entry per table of the FROM list. */
    public static JoinOrder of(JoinMode mode, JoinedSchema joined, List<TableStats> stats,
            List<JoinPredicate> joins) {
        return mode == JoinMode.SYNTAX ? syntax(joined, stats, joins) : greedy(joined, stats, joins);
    }

    /** The tables in the order they enter the plan, which is what the log calls the join order. */
    public List<Integer> tables() {
        List<Integer> tables = new ArrayList<>(List.of(firstTable));
        steps.forEach(step -> tables.add(step.table()));
        return tables;
    }

    private static JoinOrder greedy(JoinedSchema joined, List<TableStats> stats,
            List<JoinPredicate> joins) {
        boolean[] used = new boolean[joins.size()];
        List<Integer> inPlan = new ArrayList<>();
        List<Step> steps = new ArrayList<>();
        if (stats.size() == 1) {
            requireEveryPredicateUsed(joins, used);
            return new JoinOrder(0, List.of());
        }

        // The first join is the one the estimator expects to produce the fewest rows, and both of its
        // tables enter at once: the one the search named is the first step, the other one is what the
        // plan starts from. Which of the two is hashed is the build side's decision, not this one.
        Candidate candidate = smallest(joined, stats, joins, used, inPlan, 0);
        int firstTable = otherTable(joined, joins.get(candidate.predicate()), candidate.table());
        inPlan.add(firstTable);
        long planRows = stats.get(firstTable).rows();
        do {
            steps.add(new Step(candidate.table(), joins.get(candidate.predicate()), candidate.estRows(),
                    stats.get(candidate.table()).rows() < planRows));
            used[candidate.predicate()] = true;
            inPlan.add(candidate.table());
            planRows = candidate.estRows();
            candidate = inPlan.size() == stats.size() ? null
                    : smallest(joined, stats, joins, used, inPlan, planRows);
        } while (candidate != null);

        requireEveryPredicateUsed(joins, used);
        return new JoinOrder(firstTable, List.copyOf(steps));
    }

    /**
     * Week 10's plan: the FROM list left to right, with the intermediate result always building.
     * Nothing is chosen here, so nothing is logged as checked; the estimates are still computed.
     */
    private static JoinOrder syntax(JoinedSchema joined, List<TableStats> stats,
            List<JoinPredicate> joins) {
        boolean[] used = new boolean[joins.size()];
        List<Integer> inPlan = new ArrayList<>(List.of(0));
        List<Step> steps = new ArrayList<>();
        long planRows = stats.getFirst().rows();
        for (int table = 1; table < stats.size(); table++) {
            int predicate = connecting(joined, joins, used, inPlan, table);
            long estRows = estimate(joined, stats, joins.get(predicate), planRows, table);
            steps.add(new Step(table, joins.get(predicate), estRows, false));
            used[predicate] = true;
            inPlan.add(table);
            planRows = estRows;
        }
        requireEveryPredicateUsed(joins, used);
        return new JoinOrder(0, List.copyOf(steps));
    }

    /**
     * The table the estimator expects to add the fewest rows, among those a predicate connects to the
     * plan. Every combination it considers gets a log line, so that the choice can be read back from
     * the log rather than taken on trust.
     *
     * <p>An empty plan is the search for the first join, and it runs over pairs: the predicate's left
     * table plays the plan and its right table the candidate, so every pair is scored exactly once.
     * Throws IllegalArgumentException when nothing is connected, which is the cross product.
     */
    private static Candidate smallest(JoinedSchema joined, List<TableStats> stats,
            List<JoinPredicate> joins, boolean[] used, List<Integer> inPlan, long planRows) {
        Candidate best = null;
        for (int i = 0; i < joins.size(); i++) {
            JoinPredicate join = joins.get(i);
            int left = joined.resolve(join.leftColumn()).table();
            int table = entering(inPlan, left, joined.resolve(join.rightColumn()).table());
            if (used[i] || table < 0) {
                continue;
            }
            List<Integer> plan = inPlan.isEmpty() ? List.of(left) : inPlan;
            long estRows = estimate(joined, stats, join,
                    inPlan.isEmpty() ? stats.get(left).rows() : planRows, table);
            LOGGER.debug("plan={} table={} join={}={} estRows={}", String.join(";", names(joined, plan)),
                    joined.tableNames().get(table), join.leftColumn(), join.rightColumn(), estRows);
            if (best == null || estRows < best.estRows()) {
                best = new Candidate(table, i, estRows);
            }
        }
        if (best == null) {
            throw new IllegalArgumentException("no join predicate connects "
                    + String.join(", ", names(joined, outstanding(stats.size(), inPlan)))
                    + " to the other tables of the FROM list");
        }
        return best;
    }

    /**
     * What the estimator expects of joining a plan of this many rows with one more table. The NDV of
     * a column the plan carries is taken to be the NDV of the base table it came from, the assumption
     * {@code docs/optimizer-design.md} records and week 12's report may find in the numbers.
     */
    private static long estimate(JoinedSchema joined, List<TableStats> stats, JoinPredicate join,
            long planRows, int table) {
        JoinedSchema.Column left = joined.resolve(join.leftColumn());
        JoinedSchema.Column right = joined.resolve(join.rightColumn());
        return Estimator.join(planRows, stats.get(table).rows(),
                stats.get(left.table()).ndv(join.leftColumn()),
                stats.get(right.table()).ndv(join.rightColumn()));
    }

    /**
     * The table of a predicate that would enter the plan through it, or -1 if the predicate is no
     * use: both of its tables are in the plan already, or neither is and the plan has started, which
     * is the cross product. An empty plan takes the right table, its left one playing the plan.
     */
    private static int entering(List<Integer> inPlan, int left, int right) {
        if (inPlan.isEmpty()) {
            return right;
        }
        if (inPlan.contains(left) == inPlan.contains(right)) {
            return -1;
        }
        return inPlan.contains(left) ? right : left;
    }

    /** The predicate that joins this table to the tables before it, as the FROM list orders them. */
    private static int connecting(JoinedSchema joined, List<JoinPredicate> joins, boolean[] used,
            List<Integer> inPlan, int table) {
        for (int i = 0; i < joins.size(); i++) {
            JoinPredicate join = joins.get(i);
            int left = joined.resolve(join.leftColumn()).table();
            int right = joined.resolve(join.rightColumn()).table();
            if (!used[i] && entering(inPlan, left, right) == table) {
                return i;
            }
        }
        throw new IllegalArgumentException("no join predicate connects " + joined.tableNames().get(table)
                + " to the tables before it; reorder the FROM list");
    }

    /**
     * Rejects a predicate the chosen order has no place for. The join graph this engine plans is a
     * tree: every table beyond the first enters through exactly one predicate, so a predicate left
     * over is a second one between two tables that are already joined. Week 10's restriction, seen
     * from the other side, and rejecting stays more honest than silently dropping it.
     */
    private static void requireEveryPredicateUsed(List<JoinPredicate> joins, boolean[] used) {
        for (int i = 0; i < used.length; i++) {
            if (!used[i]) {
                throw new IllegalArgumentException("only one join predicate may connect two tables: "
                        + joins.get(i).leftColumn() + " = " + joins.get(i).rightColumn() + " is left over");
            }
        }
    }

    /** The table of the predicate that is not the given one. */
    private static int otherTable(JoinedSchema joined, JoinPredicate join, int table) {
        int left = joined.resolve(join.leftColumn()).table();
        return left == table ? joined.resolve(join.rightColumn()).table() : left;
    }

    /** The tables of the FROM list that the plan has not reached. */
    private static List<Integer> outstanding(int tableCount, List<Integer> inPlan) {
        return IntStream.range(0, tableCount).boxed().filter(table -> !inPlan.contains(table)).toList();
    }

    private static List<String> names(JoinedSchema joined, List<Integer> tables) {
        return tables.stream().map(table -> joined.tableNames().get(table)).toList();
    }
}

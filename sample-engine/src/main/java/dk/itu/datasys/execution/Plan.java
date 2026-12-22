package dk.itu.datasys.execution;

import dk.itu.datasys.storage.ScanStats;
import java.util.List;

/**
 * A planned query: the operator tree to run, what the planner decided about partitions while building
 * it, the table versions it was planned against, one per table of the FROM list, and the order it
 * chose to join them in. The stats are complete before the tree runs, which is the point of planning
 * the pruning instead of discovering it during the scan: the engine can say what a query will read
 * before it reads it. The versions are pinned just as early, so the plan answers from one committed
 * state per table however long it takes to drain.
 *
 * <p>The join order is the tables in the order they enter the plan, which is the FROM list only when
 * the planner had no reason to depart from it. It goes into the statement's log line, next to the
 * mode it was chosen in, because a plan nobody can read back is a plan nobody can benchmark.
 */
public record Plan(Operator root, ScanStats scanStats, List<Integer> versions, List<String> joinOrder) { }

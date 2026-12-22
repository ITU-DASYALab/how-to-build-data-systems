package dk.itu.datasys.execution;

import dk.itu.datasys.frontend.Binder;
import dk.itu.datasys.frontend.CopyStatement;
import dk.itu.datasys.frontend.CreateTableStatement;
import dk.itu.datasys.frontend.DeleteStatement;
import dk.itu.datasys.frontend.SelectStatement;
import dk.itu.datasys.frontend.SqlParser;
import dk.itu.datasys.frontend.SqlPrinter;
import dk.itu.datasys.frontend.Statement;
import dk.itu.datasys.storage.CopyStats;
import dk.itu.datasys.storage.DeleteStats;
import dk.itu.datasys.storage.Snapshot;
import dk.itu.datasys.storage.StorageEngine;
import java.io.PrintStream;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;

/**
 * Runs SQL. The script is parsed once, and every statement then goes through bind, plan, and
 * execute, in that order; the first error stops the run. The statements are numbered from one and
 * the number goes into the MDC, so a filter on statementNumber recovers everything the engine did
 * for one statement, from its prune decisions to the rows it returned.
 */
public final class Executor {

    private static final Logger LOGGER = LoggerFactory.getLogger(Executor.class);

    private static final SqlPrinter PRINTER = new SqlPrinter();

    private final StorageEngine engine;
    private final Binder binder;
    private final Planner planner;
    private final JoinMode joinMode;
    private final PrintStream out;

    private int statementNumber;

    /** Runs statements against the given engine and prints the rows of a SELECT to the given stream. */
    public Executor(StorageEngine engine, PrintStream out) {
        this(engine, out, JoinMode.OPTIMIZED);
    }

    /** The same, with the join order the {@code -j} flag asked for. */
    public Executor(StorageEngine engine, PrintStream out, JoinMode joinMode) {
        this.engine = engine;
        this.binder = new Binder(engine);
        this.planner = new Planner(engine, joinMode);
        this.joinMode = joinMode;
        this.out = out;
    }

    /**
     * Parses a script and runs its statements in order, stopping at the first error.
     */
    public void run(String sqlText) {
        for (Statement statement : new SqlParser().parse(sqlText)) {
            statementNumber++;
            MDC.put("statementNumber", String.valueOf(statementNumber));
            execute(statement);
        }
    }

    private void execute(Statement statement) {
        // The statement goes into the log before the clock starts, so that every line of one
        // statementNumber can be traced back to the SQL that produced it
        LOGGER.debug("sql={}", sqlForLog(statement));
        long startNanos = System.nanoTime();
        binder.bind(statement);
        switch (statement) {
            case CreateTableStatement create -> {
                engine.createTable(create.tableName(), create.columns());
                LOGGER.debug("statement=CREATE_TABLE table={} version=0 durationMs={}",
                        create.tableName(), millisSince(startNanos));
            }
            case CopyStatement copy -> {
                CopyStats stats = engine.copyFile(copy.tableName(), copy.csvFilePath());
                LOGGER.debug("statement=COPY table={} rows={} partitions={} version={} durationMs={}",
                        copy.tableName(), stats.rowsCopied(), stats.partitionsAdded(), stats.version(),
                        millisSince(startNanos));
            }
            case SelectStatement select -> {
                Plan plan = planner.plan(select);
                List<Object[]> resultRows = plan.root().rows();
                // The rows are in memory here: queryMs is the query alone, durationMs adds writing them out
                long queryMs = millisSince(startNanos);
                // '\n' rather than println: the CSV has to be the same bytes on every platform for a
                // byte-for-byte comparison against DuckDB to mean anything.
                resultRows.forEach(row -> out.print(toCsv(row) + "\n"));
                LOGGER.debug("statement=SELECT table={} joinOrder={} mode={} rowsOut={} partitionsRead={} partitionsPruned={} version={} queryMs={} durationMs={}",
                        field(select.tableNames()), field(plan.joinOrder()), joinMode, resultRows.size(),
                        plan.scanStats().partitionsRead(), plan.scanStats().partitionsPruned(),
                        field(plan.versions()), queryMs, millisSince(startNanos));
            }
            case DeleteStatement delete -> {
                DeleteStats stats = deleteRows(delete);
                LOGGER.debug("statement=DELETE table={} rowsDeleted={} partitionsRewritten={} partitionsCarried={} version={} durationMs={}",
                        delete.tableName(), stats.rowsDeleted(), stats.partitionsRewritten(),
                        stats.partitionsCarried(), stats.version(), millisSince(startNanos));
            }
        }
    }

    /**
     * One DELETE: pin the version, let the planner say which partitions may hold a match, and hand
     * both to the engine with the row test. A DELETE prints nothing, because stdout is the SELECT's.
     */
    private DeleteStats deleteRows(DeleteStatement delete) {
        Snapshot snapshot = engine.snapshot(delete.tableName());
        var predicate = delete.where()
                .map(where -> ColumnPredicate.of(engine.schema(delete.tableName()), where));
        return engine.delete(snapshot, planner.partitionsToRead(snapshot, delete.where().stream().toList()),
                row -> predicate.isEmpty() || predicate.get().matches(row));
    }

    /**
     * Several values as one field of a log line. A join reads several tables and pins a version of
     * each, and the log is CSV read back by position, so the separator inside a field has to be
     * something other than ',': one field stays one field however many tables the statement names.
     */
    static String field(List<?> values) {
        return values.stream().map(String::valueOf).collect(Collectors.joining(";"));
    }

    /**
     * The statement as SQL for one log line. The printer renders the AST, so the line records what the
     * engine understood rather than what was typed. Its commas become ';': a log line is CSV, read
     * back by position, and the column list of a CREATE TABLE would otherwise split it.
     */
    static String sqlForLog(Statement statement) {
        return PRINTER.print(statement).replace(',', ';');
    }

    /**
     * One row as headerless CSV. Values are written as Java writes them, which is what makes a DOUBLE
     * come out as {@code 301.0} where DuckDB prints {@code 301.0} too but other engines may not.
     */
    static String toCsv(Object[] row) {
        return Arrays.stream(row).map(String::valueOf).collect(Collectors.joining(","));
    }

    private static long millisSince(long startNanos) {
        return (System.nanoTime() - startNanos) / 1_000_000;
    }
}

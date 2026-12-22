package dk.itu.datasys;

import dk.itu.datasys.execution.Executor;
import dk.itu.datasys.execution.JoinMode;
import dk.itu.datasys.storage.StorageEngine;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;

/**
 * The SQL front door. With no arguments the engine introduces itself, with one argument it runs a
 * single statement, and with {@code -f script.sql} it runs a whole script. The rows of a SELECT go
 * to stdout as headerless CSV and nothing else does, which is what makes {@code duckdb -csv
 * -noheader} a one-pipe oracle: the same script through both engines should give the same bytes.
 */
public final class Engine {

    private static final Logger LOGGER = LoggerFactory.getLogger(Engine.class);

    /** Where the catalog and the data files live, relative to the working directory. */
    static final Path DATA_DIRECTORY = Path.of("data");

    private static final String USAGE = """
            Usage:
              ./engine                              print this message
              ./engine -c "SELECT * FROM trips"     run one statement
              ./engine -f script.sql                run a script
              ./engine -j syntax -f script.sql      join in FROM-list order, not the optimizer's

            SELECT rows go to stdout as headerless CSV; the log and errors go to stderr.
            Tables live in the data directory below the working directory.""";

    public static void main(String[] args) {
        MDC.put("sessionId", UUID.randomUUID().toString());
        MDC.put("statementNumber", "0");
        int status = run(args, System.out, System.err, DATA_DIRECTORY);
        if (status != 0) {
            // Only on failure: exec:java runs in Maven's own JVM, where System.exit(0) would end the
            // build before it reports success.
            System.exit(status);
        }
    }

    /** One run of the engine over one command line. The streams are parameters so that tests read them. */
    static int run(String[] args, PrintStream out, PrintStream err, Path dataDirectory) {
        LOGGER.debug("engine started");
        int status = execute(args, out, err, dataDirectory);
        // The script is over, so the stop line belongs to no statement again
        MDC.put("statementNumber", "0");
        LOGGER.debug("engine stopped status={}", status);
        return status;
    }

    private static int execute(String[] args, PrintStream out, PrintStream err, Path dataDirectory) {
        if (args.length == 0) {
            out.println(new Engine().teamName());
            out.println(USAGE);
            return 0;
        }
        List<String> arguments = new ArrayList<>(List.of(args));
        // The engine holds its metadata in memory and writes the catalog when it closes, so the whole
        // run is one resource: whatever the statements committed is on disk when the block ends,
        // whether the script finished or the first error stopped it.
        try (StorageEngine engine = new StorageEngine(dataDirectory)) {
            JoinMode joinMode = joinMode(arguments);
            new Executor(engine, out, joinMode).run(sql(arguments));
            return 0;
        } catch (RuntimeException e) {
            // The one place that sees every failure, so the one place that records it. Only the type
            // goes to the log: a message is foreign text that may carry commas, and the log is CSV.
            LOGGER.error("failed type={}", e.getClass().getSimpleName());
            err.println("error: " + e.getMessage());
            return 1;
        }
    }

    /**
     * The join order this run uses, taken off the command line and removed from it, so that what is
     * left says what to run. {@code -j syntax} is week 10's FROM-list order, which is how a benchmark
     * forces a plan; without the flag the planner chooses the order from its statistics.
     */
    static JoinMode joinMode(List<String> arguments) {
        int flag = arguments.indexOf("-j");
        if (flag < 0) {
            return JoinMode.OPTIMIZED;
        }
        if (flag + 1 == arguments.size()) {
            throw new IllegalArgumentException("-j needs a mode: optimized or syntax");
        }
        String mode = arguments.remove(flag + 1);
        arguments.remove(flag);
        return switch (mode) {
            case "optimized" -> JoinMode.OPTIMIZED;
            case "syntax" -> JoinMode.SYNTAX;
            default -> throw new IllegalArgumentException("-j takes optimized or syntax, not " + mode);
        };
    }

    /** The SQL of this command line: the statement after {@code -c}, or the file after {@code -f}. */
    private static String sql(List<String> arguments) {
        if (arguments.size() == 2 && arguments.getFirst().equals("-c")) {
            return terminated(arguments.get(1));
        }
        if (arguments.size() == 2 && arguments.getFirst().equals("-f")) {
            return readScript(Path.of(arguments.get(1)));
        }
        throw new IllegalArgumentException("expected -c followed by a statement or -f followed by a script");
    }

    /** A statement typed on the command line may leave off the ';' that the grammar wants. */
    static String terminated(String statement) {
        String trimmed = statement.trim();
        return trimmed.endsWith(";") ? trimmed : trimmed + ";";
    }

    private static String readScript(Path path) {
        try {
            return Files.readString(path);
        } catch (IOException e) {
            throw new IllegalArgumentException("cannot read script: " + path);
        }
    }

    String teamName() {
        return "Team Sample Solution";
    }
}

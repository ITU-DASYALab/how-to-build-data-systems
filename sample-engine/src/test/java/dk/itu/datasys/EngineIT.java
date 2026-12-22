package dk.itu.datasys;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.MDC;

/** Drives the front door as a user does: a command line in, CSV on stdout, errors on stderr. */
class EngineIT {

    /** The live log file of log4j2.xml, written below the working directory of the build. */
    private static final Path LOG_FILE = Path.of("logs", "engine.log");

    /** The two statements every script below starts with, loading trips from the golden CSV. */
    private static final String CREATE_AND_COPY = """
            CREATE TABLE trips (city STRING, distance LONG, price DOUBLE);
            COPY trips FROM '%s';
            """.formatted(TestTables.csv("trips.csv"));

    /** A whole session of the exercise: create, load twice, delete, and read what is left. */
    private static final String CREATE_COPY_COPY_DELETE_SELECT = CREATE_AND_COPY + """
            COPY trips FROM '%s';
            DELETE FROM trips WHERE distance > 200;
            SELECT * FROM trips WHERE city = 'Copenhagen';
            """.formatted(TestTables.csv("trips.csv"));

    /** The statement kind and the version of one summary line of the log. */
    private static final Pattern SUMMARY = Pattern.compile("statement=(\\w+).* version=(\\d+)");

    private final ByteArrayOutputStream out = new ByteArrayOutputStream();
    private final ByteArrayOutputStream err = new ByteArrayOutputStream();

    @Test
    void printsTheRowsOfAScriptAsHeaderlessCsv(@TempDir Path directory) throws IOException {
        int status = runScript(directory, CREATE_AND_COPY + "SELECT * FROM trips WHERE distance > 100;\n");

        assertEquals(0, status);
        assertEquals("""
                Aarhus,187,301.0
                Copenhagen,140,210.0
                Aalborg,210,340.5
                Esbjerg,299,450.25
                """, out.toString(UTF_8));
    }

    @Test
    void runsASingleStatementAgainstTheTablesOfAnEarlierRun(@TempDir Path directory) throws IOException {
        runScript(directory, CREATE_AND_COPY);
        out.reset();

        // No ';': a statement typed on the command line gets one, as it would in the DuckDB CLI
        int status = run(directory, "-c", "SELECT * FROM trips WHERE city = 'Esbjerg'");

        assertEquals(0, status);
        assertEquals("Esbjerg,299,450.25\n", out.toString(UTF_8));
    }

    /**
     * The exercise's script end to end. The second COPY appends, the DELETE rewrites both partitions
     * it wrote, and the SELECT reads what the DELETE committed: three Copenhagen rows per copy.
     */
    @Test
    void runsCreateCopyCopyDeleteAndSelectAsOneScript(@TempDir Path directory) throws IOException {
        int status = runScript(directory, CREATE_COPY_COPY_DELETE_SELECT);

        assertEquals(0, status);
        assertEquals("""
                Copenhagen,12,23.5
                Copenhagen,140,210.0
                Copenhagen,88,99.99
                Copenhagen,12,23.5
                Copenhagen,140,210.0
                Copenhagen,88,99.99
                """, out.toString(UTF_8));
    }

    /** Every summary line records the version the statement committed or read. */
    @Test
    void logsTheVersionOfEveryStatement(@TempDir Path directory) throws IOException {
        String sessionId = UUID.randomUUID().toString();
        MDC.put("sessionId", sessionId);

        assertEquals(0, runScript(directory, CREATE_COPY_COPY_DELETE_SELECT));

        assertEquals(List.of("CREATE_TABLE=0", "COPY=1", "COPY=2", "DELETE=3", "SELECT=3"),
                versions(sessionId));
    }

    @Test
    void seesThePostDeleteVersionInALaterRun(@TempDir Path directory) throws IOException {
        runScript(directory, CREATE_COPY_COPY_DELETE_SELECT);
        out.reset();
        String sessionId = UUID.randomUUID().toString();
        MDC.put("sessionId", sessionId);

        int status = run(directory, "-c", "SELECT * FROM trips WHERE distance > 200");

        assertEquals(0, status);
        assertEquals("", out.toString(UTF_8), "the deleted rows are gone from the committed version");
        assertEquals(List.of("SELECT=3"), versions(sessionId));
    }

    @Test
    void stopsAtTheFirstErrorAndLeavesStdoutClean(@TempDir Path directory) throws IOException {
        int status = runScript(directory,
                CREATE_AND_COPY + "SELECT * FROM missing;\nSELECT * FROM trips;\n");

        assertEquals(1, status);
        assertEquals("", out.toString(UTF_8), "the statement after the failing one must not have run");
        assertTrue(err.toString(UTF_8).contains("unknown table: missing"), err.toString(UTF_8));
    }

    @Test
    void leavesOneErrorLineInTheLogForAFailingStatement(@TempDir Path directory) throws IOException {
        // The session of this test, so that the assertion sees its lines and no earlier run's
        String sessionId = UUID.randomUUID().toString();
        MDC.put("sessionId", sessionId);

        assertEquals(1, run(directory, "-c", "SELECT * FROM missing"));

        List<String> errorLines = Files.readAllLines(LOG_FILE).stream()
                .filter(line -> line.contains(sessionId) && line.contains(",ERROR,")).toList();
        assertEquals(1, errorLines.size(), "one failure is one ERROR line: " + errorLines);
        assertTrue(errorLines.getFirst().endsWith("failed type=IllegalArgumentException"),
                errorLines.getFirst());
    }

    @Test
    void printsTheTeamNameAndUsageWithoutArguments(@TempDir Path directory) {
        int status = run(directory);

        assertEquals(0, status);
        assertTrue(out.toString(UTF_8).startsWith("Team Sample Solution"), out.toString(UTF_8));
        assertTrue(out.toString(UTF_8).contains("Usage:"), out.toString(UTF_8));
    }

    /** The statement kind and version of every summary line one session left in the log, in order. */
    private static List<String> versions(String sessionId) throws IOException {
        List<String> versions = new ArrayList<>();
        for (String line : Files.readAllLines(LOG_FILE)) {
            Matcher summary = SUMMARY.matcher(line);
            if (line.contains(sessionId) && summary.find()) {
                versions.add(summary.group(1) + "=" + summary.group(2));
            }
        }
        return versions;
    }

    /** Writes the script into the temporary directory and runs it through {@code -f}. */
    private int runScript(Path directory, String sqlText) throws IOException {
        Path script = Files.writeString(directory.resolve("script.sql"), sqlText);
        return run(directory, "-f", script.toString());
    }

    private int run(Path directory, String... args) {
        return Engine.run(args, print(out), print(err), directory.resolve("data"));
    }

    private static PrintStream print(ByteArrayOutputStream bytes) {
        return new PrintStream(bytes, true, UTF_8);
    }
}

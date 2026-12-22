package dk.itu.datasys.storage;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dk.itu.datasys.TestTables;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.MDC;

/**
 * Drives the public API end to end: CSV in, binary format on disk, rows and summaries back out, and a
 * version per commit. What the rows then answer is the planner's business, so pruning and comparisons
 * are tested next to it; the rewrite sets below are handed in by hand for the same reason.
 *
 * <p>The conflict tests at the bottom force their interleaving with latches rather than waiting for
 * one, so they run in milliseconds and either pass or fail for a reason.
 */
class StorageEngineIT {

    /** The row test the racing deletes use: every copy of trips.csv brings one Esbjerg row. */
    private static final Predicate<Object[]> IS_ESBJERG = row -> "Esbjerg".equals(row[0]);

    /** Writers in the test that lets every copy of one table race every other one. */
    private static final int WRITERS = 4;

    /** No wait is unbounded, so an engine that never arrives fails the test instead of hanging CI. */
    private static final int TIMEOUT_SECONDS = 10;

    @Test
    void knowsTheSchemaAndTheRowsAgainAfterARestart(@TempDir Path directory) {
        try (StorageEngine engine = TestTables.loaded(directory, "trips.csv", 2)) {
            assertEquals(1, engine.snapshot("trips").version());
        }

        try (StorageEngine restarted = new StorageEngine(directory, 2)) {
            Snapshot snapshot = restarted.snapshot("trips");

            assertEquals(TestTables.TRIPS, restarted.schema("trips"));
            assertEquals(1, snapshot.version());
            assertEquals(4, snapshot.partitionCount());
            assertArrayEquals(new Object[] {"Copenhagen", 12L, 23.5},
                    restarted.readPartition(snapshot, 0).getFirst());
            assertArrayEquals(new Object[] {"Esbjerg", 299L, 450.25},
                    restarted.readPartition(snapshot, 3).getLast());
        }
    }

    @Test
    void refusesToCreateTheSameTableTwice(@TempDir Path directory) {
        StorageEngine engine = new StorageEngine(directory);
        engine.createTable("trips", TestTables.TRIPS);
        assertThrows(IllegalArgumentException.class, () -> engine.createTable("trips", TestTables.TRIPS));
    }

    @Test
    void splitsTheFileIntoPartitionsWithTheirOwnMinAndMax(@TempDir Path directory) {
        StorageEngine engine = TestTables.loaded(directory, "trips.csv", 2);

        List<Catalog.Partition> partitions = engine.snapshot("trips").partitions;

        assertEquals(4, partitions.size());
        assertEquals(List.of(2, 2, 2, 2), partitions.stream().map(Catalog.Partition::rowCount).toList());
        assertEquals(new Catalog.Summary("Aarhus", "Copenhagen", 2), partitions.get(0).summaries().get(0));
        assertEquals(new Catalog.Summary("12", "187", 2), partitions.get(0).summaries().get(1));
        assertEquals(new Catalog.Summary("23.5", "301.0", 2), partitions.get(0).summaries().get(2));
        assertEquals(new Catalog.Summary("95", "140", 2), partitions.get(1).summaries().get(1));
        assertEquals(new Catalog.Summary("31", "210", 2), partitions.get(2).summaries().get(1));
        assertEquals(new Catalog.Summary("88", "299", 2), partitions.get(3).summaries().get(1));
    }

    @Test
    void reportsTheRangeOfAColumnInEveryPartition(@TempDir Path directory) {
        StorageEngine engine = TestTables.loaded(directory, "trips_sorted.csv", 2);

        assertEquals(List.of(new ColumnRange(12L, 31L), new ColumnRange(88L, 95L),
                new ColumnRange(140L, 187L), new ColumnRange(210L, 299L)),
                engine.columnRanges(engine.snapshot("trips"), "distance"));
    }

    @Test
    void rejectsAnUnknownTableAndAnUnknownColumn(@TempDir Path directory) {
        StorageEngine engine = TestTables.loaded(directory, "trips.csv", 2);
        Snapshot snapshot = engine.snapshot("trips");

        assertThrows(IllegalArgumentException.class, () -> engine.schema("routes"));
        assertThrows(IllegalArgumentException.class, () -> engine.copyFile("routes", "trips.csv"));
        assertThrows(IllegalArgumentException.class, () -> engine.columnRanges(snapshot, "duration"));
    }

    @Test
    void appendsThePartitionsOfASecondCopyBehindTheFirst(@TempDir Path directory) {
        StorageEngine engine = TestTables.loaded(directory, "trips.csv", 2);

        assertEquals(new CopyStats(2, 8, 4), engine.copyFile("trips", TestTables.csv("trips.csv")));

        Snapshot snapshot = engine.snapshot("trips");
        assertEquals(8, snapshot.partitionCount());
        assertEquals(16, rows(engine, snapshot).size());
        assertTrue(snapshot.partitions.get(4).offset() > snapshot.partitions.get(3).offset(),
                "the second copy writes behind the first, so its offsets are larger");
    }

    /** CREATE, COPY, COPY, DELETE are versions 0 to 3, and every version answers with its own rows. */
    @Test
    void commitsOneVersionPerStatementAndReadsTheRowsOfEachOne(@TempDir Path directory) {
        try (StorageEngine engine = new StorageEngine(directory, 2)) {
            engine.createTable("trips", TestTables.TRIPS);
            assertEquals(0, engine.snapshot("trips").version());
            assertEquals(0, rows(engine, engine.snapshot("trips")).size());

            assertEquals(1, engine.copyFile("trips", TestTables.csv("trips.csv")).version());
            assertEquals(8, rows(engine, engine.snapshot("trips")).size());

            assertEquals(2, engine.copyFile("trips", TestTables.csv("trips.csv")).version());
            assertEquals(16, rows(engine, engine.snapshot("trips")).size());

            Snapshot before = engine.snapshot("trips");
            DeleteStats stats = engine.delete(before, everyPartition(before), row -> "Esbjerg".equals(row[0]));

            assertEquals(3, stats.version());
            assertEquals(2, stats.rowsDeleted());
            assertEquals(14, rows(engine, engine.snapshot("trips")).size());
            // The version the delete read is untouched and still answers with its own rows
            assertEquals(16, rows(engine, before).size());
        }
    }

    @Test
    void rewritesThePartitionsThatLoseARowAndCarriesTheOthersUnchanged(@TempDir Path directory) {
        StorageEngine engine = TestTables.loaded(directory, "trips_sorted.csv", 2);
        Snapshot before = engine.snapshot("trips");

        // Of the four partitions only 210/299 can hold a distance above 250, so only it is rewritten
        DeleteStats stats = engine.delete(before, List.of(3), row -> (Long) row[1] > 250L);

        assertEquals(new DeleteStats(2, 1, 1, 3), stats);
        Snapshot after = engine.snapshot("trips");
        assertEquals(before.partitions.subList(0, 3), after.partitions.subList(0, 3),
                "a carried partition keeps the offset and the summaries it already had");
        assertEquals(List.of(12L, 31L, 88L, 95L, 140L, 187L, 210L), distances(engine, after));
    }

    @Test
    void commitsNoVersionForADeleteThatMatchesNothing(@TempDir Path directory) {
        StorageEngine engine = TestTables.loaded(directory, "trips_sorted.csv", 2);
        Snapshot before = engine.snapshot("trips");

        // Every partition may hold a distance above 100, and none of them holds one above 1000
        DeleteStats stats = engine.delete(before, everyPartition(before), row -> (Long) row[1] > 1000L);

        assertEquals(new DeleteStats(1, 0, 0, 4), stats);
        assertEquals(before.partitions, engine.snapshot("trips").partitions);
    }

    @Test
    void leavesATableWithoutPartitionsWhenEveryRowIsDeleted(@TempDir Path directory) {
        StorageEngine engine = TestTables.loaded(directory, "trips.csv", 2);
        Snapshot before = engine.snapshot("trips");

        DeleteStats stats = engine.delete(before, everyPartition(before), row -> true);

        assertEquals(new DeleteStats(2, 8, 4, 0), stats);
        assertEquals(0, engine.snapshot("trips").partitionCount());
    }

    @Test
    void seesThePostDeleteVersionAfterARestart(@TempDir Path directory) {
        try (StorageEngine engine = TestTables.loaded(directory, "trips_sorted.csv", 2)) {
            engine.delete(engine.snapshot("trips"), List.of(3), row -> (Long) row[1] > 250L);
        }

        try (StorageEngine restarted = new StorageEngine(directory, 2)) {
            Snapshot snapshot = restarted.snapshot("trips");

            assertEquals(2, snapshot.version());
            assertEquals(List.of(12L, 31L, 88L, 95L, 140L, 187L, 210L), distances(restarted, snapshot));
        }
    }

    /** A DELETE parked right before its commit, a COPY committing meanwhile: the DELETE aborts. */
    @Test
    void abortsTheDeleteWhoseTableMovedWhileItWorked(@TempDir Path directory) {
        StorageEngine engine = TestTables.loaded(directory, "trips.csv", 2);
        Snapshot base = engine.snapshot("trips");

        Throwable failure =
                racedAgainstACopy(engine, () -> engine.delete(base, everyPartition(base), IS_ESBJERG));

        assertInstanceOf(ConflictException.class, failure);
        // The copy is the only statement that committed, so the table holds its rows and nothing else
        assertEquals(2, engine.snapshot("trips").version());
        assertEquals(16, rows(engine, engine.snapshot("trips")).size());
    }

    /** The same race between two COPY statements: one key, one winner, whatever the statement is. */
    @Test
    void abortsTheCopyThatReachesTheCommitSecond(@TempDir Path directory) {
        StorageEngine engine = TestTables.loaded(directory, "trips.csv", 2);

        Throwable failure = racedAgainstACopy(engine,
                () -> engine.copyFile("trips", TestTables.csv("trips.csv")));

        assertInstanceOf(ConflictException.class, failure);
        assertEquals(2, engine.snapshot("trips").version());
        assertEquals(16, rows(engine, engine.snapshot("trips")).size());
    }

    /** A clean failure is one that can simply be retried: the same delete on the new base commits. */
    @Test
    void runsTheAbortedDeleteAgainOnTheVersionThatWon(@TempDir Path directory) {
        StorageEngine engine = TestTables.loaded(directory, "trips.csv", 2);
        Snapshot base = engine.snapshot("trips");
        racedAgainstACopy(engine, () -> engine.delete(base, everyPartition(base), IS_ESBJERG));

        Snapshot afterTheAbort = engine.snapshot("trips");
        DeleteStats rerun = engine.delete(afterTheAbort, everyPartition(afterTheAbort), IS_ESBJERG);

        assertEquals(3, rerun.version());
        assertEquals(2, rerun.rowsDeleted(), "both copies' Esbjerg rows, not just the base version's");
        assertEquals(14, rows(engine, engine.snapshot("trips")).size());
        // What the aborted attempt wrote is still in the file and still reachable from no version
        assertEquals(16, rows(engine, afterTheAbort).size());
    }

    /**
     * A writer on another thread tags its log lines with the engine's session and a statement number
     * of its own. Both fields are columns of the CSV log, and an empty one is not a gap in a line but
     * a line the engine can no longer read back with its own COPY, which is how the conflict evidence
     * of week 9 is produced.
     */
    @Test
    void logsAWriterOnAnotherThreadWithTheSessionOfTheEngine(@TempDir Path directory) throws Exception {
        StorageEngine engine = TestTables.loaded(directory, "trips.csv", 2);
        ExecutorService threads = Executors.newSingleThreadExecutor();
        try {
            String session = threads.submit(() -> {
                engine.copyFile("trips", TestTables.csv("trips.csv"));
                return MDC.get("sessionId");
            }).get();

            assertNotNull(session, "a thread that writes to the engine ends up inside its session");
            assertEquals(MDC.get("sessionId"), session);
            assertEquals("0", threads.submit(() -> MDC.get("statementNumber")).get());
        } finally {
            threads.shutdown();
        }
    }

    /**
     * Two writers whose appends overlap in time, which the test above cannot arrange because a writer
     * reserves and writes in one breath. The first one is parked in that gap, so it holds a reserved
     * range while the second one appends and commits; releasing it must not disturb what the winner
     * committed. The two copies bring the same rows in a different order, so bytes that land in the
     * wrong place are bytes that can be told apart.
     */
    @Test
    void leavesTheWinnersBytesAloneWhenAParkedWriterFillsItsReservation(@TempDir Path directory) {
        // One partition per copy, so each writer reserves exactly one run of bytes
        StorageEngine engine = TestTables.loaded(directory, "trips.csv", 8);
        CountDownLatch reserved = new CountDownLatch(1);
        CountDownLatch winnerCommitted = new CountDownLatch(1);
        engine.beforeWrite = () -> {
            reserved.countDown();
            await(winnerCommitted);
        };
        ExecutorService threads = Executors.newSingleThreadExecutor();
        try {
            Future<?> parked =
                    threads.submit(() -> engine.copyFile("trips", TestTables.csv("trips_sorted.csv")));
            await(reserved);
            engine.beforeWrite = () -> { };
            engine.copyFile("trips", TestTables.csv("trips.csv"));
            winnerCommitted.countDown();

            assertInstanceOf(ConflictException.class,
                    assertThrows(ExecutionException.class, parked::get).getCause());
        } finally {
            threads.shutdown();
        }

        Snapshot winner = engine.snapshot("trips");
        assertEquals(2, winner.version());
        assertEquals(List.of(12L, 187L, 95L, 140L, 210L, 31L, 88L, 299L),
                distances(engine, winner).subList(8, 16),
                "the partition the winner committed still reads back as the rows it wrote");
    }

    /**
     * Every writer of one table racing every other, each one running again on the version that beat
     * it. What this pins down is the commit rather than the append: a conflict costs the work but no
     * rows, so all four copies are in the table when the last one returns.
     */
    @Test
    void keepsEveryRowWhenFourCopiesOfOneTableRunAtOnce(@TempDir Path directory) throws Exception {
        StorageEngine engine = new StorageEngine(directory, 2);
        engine.createTable("trips", TestTables.TRIPS);
        CountDownLatch startGate = new CountDownLatch(1);
        ExecutorService threads = Executors.newFixedThreadPool(WRITERS);
        try {
            List<Future<CopyStats>> copies = new ArrayList<>();
            for (int writer = 0; writer < WRITERS; writer++) {
                copies.add(threads.submit(() -> {
                    await(startGate);
                    return copyUntilItCommits(engine);
                }));
            }
            startGate.countDown();
            for (Future<CopyStats> copy : copies) {
                copy.get();
            }
        } finally {
            threads.shutdown();
        }

        Snapshot snapshot = engine.snapshot("trips");
        assertEquals(WRITERS, snapshot.version(), "one committed version per copy");
        assertEquals(4 * WRITERS, snapshot.partitionCount());
        assertEquals(everyDistanceOncePerWriter(), sortedDistances(engine, snapshot));
    }

    /**
     * Runs the writer on another thread, parks it in the hook right before its commit, commits a copy
     * of trips.csv from this thread meanwhile, and then lets it go on into its validation. Returns
     * what the parked writer threw.
     */
    private static Throwable racedAgainstACopy(StorageEngine engine, Callable<?> writer) {
        CountDownLatch atTheCommit = new CountDownLatch(1);
        CountDownLatch winnerCommitted = new CountDownLatch(1);
        engine.beforeCommit = () -> {
            atTheCommit.countDown();
            await(winnerCommitted);
        };
        ExecutorService threads = Executors.newSingleThreadExecutor();
        try {
            Future<?> loser = threads.submit(writer);
            await(atTheCommit);
            // The parked writer holds the old hook, so the winner can be kept out of it from here
            engine.beforeCommit = () -> { };
            engine.copyFile("trips", TestTables.csv("trips.csv"));
            winnerCommitted.countDown();
            return assertThrows(ExecutionException.class, loser::get).getCause();
        } finally {
            threads.shutdown();
        }
    }

    /** A copy that keeps its work by running again on the version that beat it to the commit. */
    private static CopyStats copyUntilItCommits(StorageEngine engine) {
        for (int attempt = 0; attempt < 100; attempt++) {
            try {
                return engine.copyFile("trips", TestTables.csv("trips.csv"));
            } catch (ConflictException conflict) {
                // First committer wins, and the loser's rows are still valid on the newer version
            }
        }
        throw new IllegalStateException("a copy lost one hundred races in a row");
    }

    private static void await(CountDownLatch latch) {
        try {
            assertTrue(latch.await(TIMEOUT_SECONDS, TimeUnit.SECONDS), "the other writer never arrived");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    /** The distances of trips.csv, sorted, each one as often as the table was copied. */
    private static List<Long> everyDistanceOncePerWriter() {
        return Stream.of(12L, 31L, 88L, 95L, 140L, 187L, 210L, 299L)
                .flatMap(distance -> Collections.nCopies(WRITERS, distance).stream())
                .toList();
    }

    /** The rewrite set of a delete that prunes nothing: every partition of the snapshot. */
    private static List<Integer> everyPartition(Snapshot snapshot) {
        return IntStream.range(0, snapshot.partitionCount()).boxed().toList();
    }

    private static List<Object[]> rows(StorageEngine engine, Snapshot snapshot) {
        List<Object[]> rows = new ArrayList<>();
        for (int number = 0; number < snapshot.partitionCount(); number++) {
            rows.addAll(engine.readPartition(snapshot, number));
        }
        return rows;
    }

    private static List<Object> distances(StorageEngine engine, Snapshot snapshot) {
        return rows(engine, snapshot).stream().map(row -> row[1]).toList();
    }

    /** Every distance in the table in order, which is what a partition read at a wrong offset breaks. */
    private static List<Long> sortedDistances(StorageEngine engine, Snapshot snapshot) {
        return rows(engine, snapshot).stream().map(row -> (Long) row[1]).sorted().toList();
    }
}

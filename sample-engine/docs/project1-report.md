# Project 1: A Small Data System, and What It Costs

Team Sample Solution. How to Build Data Systems, Fall 2026.

The engine stores tables as partitioned binary files, keeps their metadata and per-partition min/max
summaries in one catalog, and answers `CREATE TABLE`, `COPY`, and single-table `SELECT` statements
through a SQL front door. Every statement it runs, it also logs as CSV, which is the one format it
can read back with its own `COPY`. This report distils the design records in `docs/`, then measures
the engine against DuckDB on the same files and the same statements.

## 1. Architecture

```
        SQL text        ./engine -c "SELECT ..."   |   ./engine -f script.sql
             |
    +--------v---------+
    |    SqlParser     |  ANTLR lexer and parser, one AST per statement
    +--------+---------+
             |  Statement:  CreateTableStatement | CopyStatement | SelectStatement
    +--------v---------+
    |      Binder      |  table, column, and constant type checked against the catalog
    +--------+---------+
             |  bound statement
    +--------v---------+
    |     Planner      |  min/max summaries decide which partitions can hold a match
    +--------+---------+
             |  Plan:  Filter(Scan(table, survivingPartitions))  +  ScanStats
    +--------v---------+
    |     Executor     |  drains the operator tree, prints rows as headerless CSV to stdout
    +--------+---------+
             |  createTable / copyFile / columnRanges / readPartition
    +--------v---------+
    |  StorageEngine   |  catalog.json  +  one <table>.dat per table
    +--------+---------+
             |
             |  every component writes CSV log lines, tagged with session and statement
    +--------v---------+
    | logs/engine.log  | -----> COPY logs FROM 'logs/engine.log'  (back into the engine)
    +------------------+
```

A statement crosses the whole diagram once. `SqlParser` turns text into records; the `Binder`
validates them against the catalog and throws before anything executes; the `Planner` consults the
catalog's summaries, decides partition by partition whether a match is possible, and builds the
operator tree; the `Executor` opens the tree, pulls rows, and writes them as CSV. Nothing but
`SELECT` rows reaches stdout, which is what lets `duckdb -csv -noheader` act as a differential oracle
over the same script.

### 1.1 One catalog file, in JSON

All metadata lives in a single `catalog.json` at the root of the data directory: schemas, the
partition list of every table, and the min/max summary of every column of every partition. The
alternative, one metadata file per table or a binary format of our own, was rejected because the
catalog is small, is always read as a whole, and will have to move atomically in Part 2. One file is
one rename.

The cost is visible in this report's measurements. Every statement constructs a `StorageEngine`,
which loads and parses the whole catalog before any work begins, and the catalog grows with the
table: 4,449 partitions at 100 MB, each with three summaries. That is a fixed cost per statement
that scales with data volume, and section 2.5 measures it at about 4 microseconds per partition.

### 1.2 Statistics in the catalog, not in the data file

The min and max of each column of each partition are computed during `COPY` and stored in the
catalog, not in a footer of the data file. This is the decision that shapes the query path: the
planner can prune without opening a data file at all, so a fully pruned query performs zero data
I/O, and the prune decisions appear in the log before the first byte of data is read.

A footer would have kept the statistics next to the data they describe, at the price of one read per
partition just to decide not to read it. For an engine whose whole point is to skip partitions, that
trade is the wrong way round.

### 1.3 Row-major binary data files, written through `DataOutput`

A table is one file: a small header, then rows written field by field in schema order, with the byte
offset and row count of every partition recorded in the catalog. The engine writes with
`DataOutputStream` and reads with `RandomAccessFile`, whose contracts specify big-endian, so writer
and reader agree by construction rather than by convention.

Row-major is the honest choice for the query the engine actually answers, `SELECT *`, which returns
whole rows. It also puts a ceiling on the engine: a columnar layout would let a predicate on `city`
read only that column, and section 2.5 shows that scanning is where the engine spends its time. The
change would be confined to `DataFile` and a per-column offset in `Catalog.Partition`.

### 1.4 Partitions of 1024 rows

`maxRowsPerPartition` is 1024 by default and a constructor argument everywhere else. It sets the
granularity of pruning: fewer rows per partition means tighter summaries and more partitions skipped,
at the price of more catalog entries and more seeks. 1024 keeps a partition of narrow rows in the
tens of kilobytes and the catalog at a few thousand entries for a 100 MB table. The tests use 2, so
that the eight-row golden file becomes four partitions and pruning is observable by hand. The
parameter is not reachable from the front door, which is where this design bites: the experiment
below could not sweep it without adding a knob to the engine, so it sweeps data size and order.

### 1.5 The log is CSV, and the engine reads it

Seven columns, `timestamp, sessionId, statementNumber, threadId, logLevel, className, logMessage`,
one line per event, never a comma inside a message. Two levels only: `DEBUG` records work, `ERROR`
records a failure. `sessionId` and `statementNumber` come from the MDC, `className` from the logger.

Every statement also enters the log as SQL, rendered by `SqlPrinter` from the bound AST rather than
copied from the input, so the line records what the engine understood. Its commas become semicolons,
because the line has to survive being read back by position:

```
2026-08-04 18:19:12.031,<session>,2,3,DEBUG,Executor,sql=COPY trips FROM 'csv/trips_100MB.csv';
2026-08-04 18:19:12.033,<session>,1,3,DEBUG,Executor,sql=CREATE TABLE trips (city STRING; distance LONG; price DOUBLE);
```

That line is what makes a run findable afterwards. The measurement harness locates a point by the
`COPY` that names its file, reads the `sessionId` out of that line, and then takes the statements of
that session, which is how the numbers in section 2.3 were extracted from one log holding all five
sessions of the sweep.

The format is deliberately the engine's own input format, so analysing the engine needs no new tool:

```sql
CREATE TABLE logs (timestamp STRING, sessionId STRING, statementNumber LONG, threadId LONG,
                   logLevel STRING, className STRING, logMessage STRING);
COPY logs FROM 'logs/engine.log';
SELECT * FROM logs WHERE className = 'Executor';
```

The price of never escaping is that foreign text may never enter a message. Exception messages
therefore stay out of the log; an `ERROR` line records the exception type, and the message goes to
stderr for the user.

## 2. Measurements

### 2.1 Question and setup

The experiment was designed in week 5 and is recorded in `docs/experiment-design.md`, written before
the first measurement. It asks how the runtime of one `SELECT` grows with the size of `trips.csv`,
with and without pruning, and how that growth compares with DuckDB.

`bench/generate.py` writes five CSV files of 1 kB, 100 kB, 1 MB, 10 MB, and 100 MB from a fixed seed
(20260804). Each row is `city,distance,price`: the city is drawn uniformly from the six cities of the
course data, the distance at random, and the price is an ascending sequence centred on 1,000,000, so
the file is sorted by price, starts below that value, ends above it, and exactly one row matches it
at every size. The two statements are

```sql
SELECT * FROM trips WHERE city = 'Copenhagen';     -- Q1: nothing can be pruned
SELECT * FROM trips WHERE price = 1000000.0;       -- Q2: one partition survives
```

Q1 reads every partition at every size, because 1024 random rows out of six cities practically always
contain both the smallest and the largest city. Q2 keeps exactly one partition, because the price
summaries are disjoint and ordered. The engine's own log confirms both, here at 100 MB:

```
statement=SELECT table=trips rowsOut=759387 partitionsRead=4449 partitionsPruned=0    durationMs=7827
statement=SELECT table=trips rowsOut=1      partitionsRead=1    partitionsPruned=4448 durationMs=17
```

`bench/run.py` loads each file into a fresh database in each engine and then runs each statement five
times in one session. Runtimes come from each engine's own instrumentation: ours out of the log, by
finding the `sql=COPY` line that names the file of this point, reading its `sessionId`, and taking
that session's twelve `statement=` lines in `statementNumber` order; DuckDB's from its `.timer on`
real time. Rows are redirected to a file, so no terminal I/O is measured, and both engines' result
files were compared: identical at every size, which makes DuckDB the oracle for correctness as well
as the yardstick for speed.

**Conditions.** WSL2 on Linux 6.18, 8 cores, 7 GB of RAM, OpenJDK 25.0.3, heap fixed at `-Xmx4g` via
`ENGINE_JAVA_OPTS`, DuckDB v1.5.2, engine at commit `c066f80` plus the `sql=` statement line of
section 1.5, `maxRowsPerPartition` at its default of 1024. All experiment files, both databases, and the log live on the Linux-native ext4 filesystem, for
the reason given in section 2.5.

### 2.2 The hypotheses, as written before the run

- **H1:** "At every size that both engines complete, the median runtime of our engine divided by the
  median runtime of DuckDB is about 10. The claim is confirmed if that ratio stays between 3 and 30 at
  every point of Q1, refuted if any point falls outside it, and refuted in the more interesting
  direction if the ratio grows with the file size instead of holding steady."
- **H2:** "DuckDB is sub-linear, `b < 0.9` ... Our engine is super-linear, `b > 1.1`", fitting
  `time = a * size^b` over the points from 100 kB upwards.
- **H3:** "Pruning keeps one partition out of `n`, so the work that scales with the file disappears:
  our median runtime for Q2 is expected to be the same at 100 MB as at 1 kB, within the spread of the
  five repetitions." Confirmed if the 100 MB median is within a factor of 2 of the 1 kB median.

### 2.3 Results

Load, one run per point. The row counts are 47, 4,613, 46,040, 460,291, and 4,555,522.

| CSV size | ours (ms) | DuckDB (ms) | ratio |
|---|---|---|---|
| 1 kB | 10 | 20 | 0.5x |
| 100 kB | 44 | 33 | 1.3x |
| 1 MB | 183 | 55 | 3.3x |
| 10 MB | 588 | 189 | 3.1x |
| 100 MB | 3674 | 591 | 6.2x |

Q1, `WHERE city = 'Copenhagen'`, five executions per point, milliseconds. The five runs of every
point are in `bench/results/measurements.csv`; here are the first (cold) run, the median, and the
spread:

| CSV size | ours: cold | ours: median | ours: min-max | DuckDB: cold | DuckDB: median | DuckDB: min-max | ratio |
|---|---|---|---|---|---|---|---|
| 1 kB | 6 | 0 | 0-6 | 1 | 1 | 0-2 | n/a |
| 100 kB | 39 | 13 | 11-39 | 1 | 1 | 0-1 | 13.0x |
| 1 MB | 135 | 82 | 72-135 | 4 | 6 | 4-7 | 13.7x |
| 10 MB | 887 | 713 | 694-887 | 33 | 26 | 25-33 | 27.4x |
| 100 MB | 7827 | 7827 | 7620-7925 | 309 | 360 | 298-480 | 21.7x |

Q2, `WHERE price = 1000000.0`, same layout:

| CSV size | ours: cold | ours: median | ours: min-max | DuckDB: cold | DuckDB: median | DuckDB: min-max | ratio |
|---|---|---|---|---|---|---|---|
| 1 kB | 0 | 0 | 0-0 | 1 | 1 | 1-2 | n/a |
| 100 kB | 2 | 2 | 2-2 | 1 | 1 | 0-1 | 2.0x |
| 1 MB | 3 | 2 | 2-3 | 1 | 0 | 0-1 | n/a |
| 10 MB | 4 | 3 | 3-4 | 1 | 1 | 0-1 | 3.0x |
| 100 MB | 27 | 18 | 15-27 | 2 | 1 | 0-2 | 18.0x |

A ratio of n/a means one of the medians was below the 1 ms resolution of the timers. Fitting
`time = a * size^b` over the four points from 100 kB upwards gives `b = 0.93` for our Q1, `b = 0.83`
for DuckDB's Q1, and `b = 0.30` for our Q2.

Figure 1 plots the Q1 medians as grouped bars, one group per file size, two bars per group, on a
logarithmic millisecond axis. Figure 2 does the same for Q2 on the same scale, so the two charts can
be read side by side.

<!-- charts to be inserted: ![Figure 1](figures/q1.png) and ![Figure 2](figures/q2.png);
     the numbers behind them are in bench/results/measurements.csv -->

### 2.4 Verdicts

**H1 is confirmed on its band and refuted on its shape.** The Q1 ratio stays inside the predicted 3
to 30 at every measured point, but it is not steady: 13.0x at 100 kB, 13.7x at 1 MB, 27.4x at 10 MB,
21.7x at 100 MB. The design named this outcome in advance as the more interesting refutation. "About
ten times" is the right order of magnitude and the wrong constant; at the sizes where the engines do
real work, the gap is closer to 20x. At 1 kB the ratio is not measurable at all, because the timers
resolve to 1 ms and our median there is 0.

**H2 is half confirmed.** DuckDB is sub-linear as predicted, `b = 0.83 < 0.9`: its fixed cost per
query amortises over more rows. Our engine is not super-linear. The fit gives `b = 0.93`, slightly
sub-linear, so the prediction `b > 1.1` is refuted. The reasoning behind the prediction was that the
catalog and the boxing would cost more per row as the table grows. The catalog does cost more per
statement, but it is measured in milliseconds while the scan is measured in seconds, so it never
shows up in Q1's slope. Boxing is per row and therefore linear, not super-linear, and the heap of
4 GB was large enough that garbage collection never entered a regime where it could bend the curve.
The honest summary is that our engine is a constant factor of about 20 slower than DuckDB, not an
asymptotically worse engine, over the range measured.

**H3 is refuted in its strict form and confirmed in its spirit.** Q2's median rises from 0 ms at 1 kB
to 18 ms at 100 MB, far outside the factor of 2 the design demanded. But from 100 kB to 100 MB, three
decades of data growth, Q1 rises by a factor of 602 while Q2 rises by a factor of 9, and the
mechanism behind those 18 ms is exactly the one the design predicted would break the claim: the
planner reads the summary of every partition and logs one decision line per partition before the scan
opens one. At 100 MB that is 4,449 partitions for a query that reads one, which works out at 4.0
microseconds per partition. Pruning removes the cost of scanning. It does not remove the cost of
deciding what to scan, and that cost is linear in the number of partitions.

### 2.5 Discussion

**Where the time goes.** At 100 MB our Q1 costs 1.72 microseconds per input row against DuckDB's
0.079, a factor of 22 that is spread over reading a partition into boxed `Object[]` rows, pulling
them one at a time through `Filter(Scan(...))`, formatting each surviving row with a stream, and
writing it to stdout. Loading is our best relative showing, 0.81 microseconds per row against DuckDB's
0.130, a factor of 6.2: `COPY` is a straight-line pass over the file, and a straight-line pass is
something a simple engine can do nearly as well as a complex one. The 1 kB load, where we appear
twice as fast as DuckDB, is startup noise in both engines and should not be read as a result.

**The surprise, and why the working directory is on ext4.** The first attempt at this sweep ran
inside the repository, which lives on `/mnt/c`, a Windows drive mounted through drvfs. Q1 at 10 MB
did not finish in ten minutes. The cause is in our own code: `Executor` writes each row with
`out.print(row + "\n")`, and `System.out` flushes on every line, so every row of the result is one
filesystem write. On drvfs each of those is a Windows syscall. The same 1 kB Q1 that takes 0 to 1 ms
on ext4 took 30 ms there, all of it in four log lines and a handful of result rows. Moving the
experiment to ext4 removed a factor that had nothing to do with either engine's design. It also
identified a real defect in ours: an engine that flushes per row is at the mercy of whatever it writes
to.

**The log rotated during the experiment, and it did not matter.** The 100 MB session alone wrote more
than 10 MB of log, mostly the planner's 4,449 decision lines per statement, so `engine.log` rolled
over to `engine-1.log` mid-session. Because a point is identified by its `sql=COPY` line and then by
its `sessionId`, neither a file nor a byte offset has to be right, and the five sessions of the sweep
share one log without ambiguity.

The dogfood loop reads the numbers back through the engine itself. Ingesting the log and filtering by
the session of the 10 MB point returns that point in full: five `durationMs` of 887, 741, 713, 697,
694 for Q1 and 4, 3, 3, 3, 3 for Q2, each preceded by the `sql=` line of the statement that produced
it, and each equal to what the harness recorded. One limit is worth naming: the session has to be
looked up outside the engine, because the `sql=COPY` line contains single quotes and the grammar has
no escape for a quote inside a string literal, so that predicate cannot be written in our own SQL.
Everything after the lookup, `WHERE sessionId = '...'`, is the engine analysing itself.

**Variance.** Run 1 is the slowest at almost every point, by 20 to 300 percent at the small sizes,
which is JIT compilation and a cold page cache; from run 2 the five executions agree within a few
percent. The one exception is Q2 at 100 MB, where run 5 took 25 ms against a median of 18 ms. The
spread is reported in the tables rather than smoothed away.

**Threats to validity.** Q1 returns about one row in six and Q2 returns one row, so part of the Q1
gap is output formatting rather than scanning. DuckDB's 1 ms timer resolution makes the two smallest
points uninformative. Only five repetitions were taken per point, and CPU frequency scaling was not
controlled for.

## 3. Reflections

**What we would do differently.** Three things, in the order the measurements ranked them. First,
buffer stdout. One `BufferedOutputStream` around `System.out` removes a syscall per row and would cost
one line of code; the drvfs episode showed how badly the current behaviour degrades when writes are
expensive. Second, stream `COPY` instead of reading the whole CSV into memory: the current
implementation holds 4.5 million boxed rows at the 100 MB point, which is what sets the practical
ceiling of the engine at this heap size, and the fix is a loop that fills one partition at a time.
Third, make `maxRowsPerPartition` reachable from the front door. It is the engine's one tuning knob
and the experiment could not sweep it, which is a poor position to be in when the whole design rests
on partition granularity.

We would also reconsider logging one line per partition decision. It is exactly the right thing at
eight partitions and the wrong thing at 4,449: it dominates the planning cost we measured in H3, and
it rotated the log mid-experiment. A summary line with the counts, plus per-partition lines only when
a debug flag asks for them, would keep the evidence without the cost.

**One bug that mattered.** In week 5, the error census `SELECT * FROM logs WHERE logLevel = 'ERROR'`
returned lines whose `statementNumber` was 0, even for failures that happened inside statement 7.
The cause was an ordering mistake between two components. `Executor.run` reset the MDC counter to 0
in a `finally` block, so when a statement threw, the counter was already back to 0 by the time the
exception reached the front door, where the `ERROR` line is written. Every failure was therefore
recorded as belonging to no statement, and the two most useful queries over the log, the error census
and one statement's biography, could not be joined.

It was found by dogfooding rather than by a test: the column was there, the value was wrong, and it
only looked wrong when the log was read as data. The fix moved the reset out of the executor's
`finally` and into the front door, just before the engine's stop line, so a failing statement keeps
its number for the one line that reports it. `EngineIT` now asserts that a deliberately failing
statement leaves exactly one `ERROR` line in `logs/engine.log` for its session, which catches the
regression where a failure would be logged nowhere or logged twice.

## 4. AI-usage reflection

Claude Code wrote most of the first draft of most classes in this repository, under the course policy
of allowed, owned, understood. It was fastest where the work was mechanical and the target was
unambiguous: the ANTLR grammar and the visitor that walks it, the binary read and write pair in
`DataFile`, the test fixtures, and the Maven wiring for the shade plugin. The Volcano operators came
out close to what we wanted on the first attempt, because the interface was specified before the
prompt was written.

It misled us twice in ways worth recording. The first was scope: asked to add per-statement context
to the log, it produced an `MdcScope` abstraction with try-with-resources semantics for a value that
is set in exactly one place. We deleted it and kept two `MDC.put` calls. The second is the concrete
example we would defend in a review. Asked to make every failure leave an `ERROR` line, it added a
`sanitize` helper that replaced commas, quotes, and newlines in exception messages, and logged
`failed type=... message=<sanitized text>`. The code was correct and tested, and it was still the
wrong design: the log's whole safety property is that a message never contains a comma by
construction, and sanitising foreign text at the gate trades that guarantee for a heuristic that has
to be maintained at every future call site. We rejected it, and the `ERROR` line now records the
exception type only, with the message going to stderr where a human reads it. The generated code
answered the prompt; it did not respect the invariant the format is built on, and only a reviewer who
knew that invariant would have noticed.

The pattern across the project is that AI is good at the code and indifferent to the constraints that
make a design coherent. The constraints come from the review, which is where the ownership in the
policy actually lives.

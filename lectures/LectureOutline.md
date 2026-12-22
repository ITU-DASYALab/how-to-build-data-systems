# How to Build Data Systems: Lecture Outline

**IT University of Copenhagen · MSc level · 7.5 ECTS · 12 weeks**
Each week: 2-hour lecture + 2-hour exercise session. Implementation language: **Java**.
Students build an analytical database engine from scratch in three stacked project parts ((1) storage and filtered scans, (2) deletes and light-weight transactions, (3) multi-table joins and plan optimization) and use the engine to analyze its own query logs ("eat your own dog food", Snowhouse-style). Report hand-ins on Oct 22, Nov 12, and Dec 3.

Each lecture is 2×45 minutes, which translates to 40–60 slides. The lecture-by-lecture sections below list the content as slide-ready bullets, grouped into segments with an approximate slide count per segment.

---

## Design principles

1. **Every lecture feeds the project.** Lectures deliver exactly the concepts students need in the exercise session that afternoon and in the project weeks that follow.
2. **DuckDB syntax compatibility is a feature.** Every supported command runs unchanged in DuckDB. Students get a free reference oracle for differential testing, a familiar playground for experiments, and a reminder that their engine speaks a real dialect.
3. **The dogfood loop grows with the engine.** The engine emits **CSV log lines**, the one format the engine itself can ingest with its own `COPY` command. Part 1: load the log once and filter it. Part 2: re-ingest rotated log files with repeated `COPY` and retire old lines with `DELETE`. Part 3: join logs with dimension tables to analyze the students' own optimizer experiments.
4. **Engineering practice is curriculum, not overhead.** Pull requests, mandatory code review, CI, testing, benchmarking methodology, and releases are taught in lectures 1 and 6 and required from the first line of code.
5. **Continuity with Introduction to Database Systems.** Intro DB (Spring 2026) introduced the DBMS architecture, the three join algorithms (nested-loop, hash, sort-merge as standalone Java methods), **min/max summaries** with row groups and pruning potential (Lecture 9), the **NSM/DSM/PAX storage models** (Lecture 11), transactions and isolation with locking vs. snapshotting (Lecture 8), indexes (Lecture 10), and RBAC (Lecture 7). This course reuses that terminology and those mental models, and has students *build* the analytical half inside a real engine.
6. **Readings mix seminal papers with industry writing**, one primary reading per week, each informing a design decision students face that week. Readings are presented and discussed in the lecture, by lecturers and students both.
7. **Deliberately out of scope:** durability/recovery (WAL), full isolation-level theory, distributed execution, streaming. Mentioned in lectures 1 and 12 with pointers, so students know what a "full" DBMS adds.

---

## Course policies: pull requests, code review, and AI-written code

All project work flows through **pull requests with mandatory code review**. This is both an engineering practice and the course's answer to AI-assisted development:

* The main branch is protected. Every change enters via a PR with green CI and **at least one approving review from a teammate** (for solo setups: an assigned cross-team review buddy).
* PRs are kept small and described properly: what changed and why, and how it was tested.
* **AI-assisted coding is explicitly allowed**, including agentic coding tools, but the author owns every merged line and must be able to explain it. Reviewers are expected to ask "why" questions; understanding is additionally checked in exercise sessions, report reflections, and the oral exam. At the exam itself, no generative AI is allowed under any circumstances.
* Review is graded as participation evidence: PR history, review comments given and received.
* Standing references (introduced in lecture 1, used all semester): Fowler, [*Continuous Integration*](https://martinfowler.com/articles/continuousIntegration.html); Google, [*Code Review Developer Guide*](https://google.github.io/eng-practices/review/); Google SRE book, [ch. 8 *Release Engineering*](https://sre.google/sre-book/release-engineering/).

---

## The three project parts

Teams of 2 recommended, the official exam group size (and code review stays natural). Every part ends with a **written report**, submitted via LearnIT, whose required sections and page count are set by the part's final exercise sheet and always include a reflection on AI usage, plus an optional short demo in the exercise session. The three reports are the course's mandatory activities and feed directly into the exam: students submit a report based on the three hand-ins plus a link to the GitHub repository, followed by an individual 20-minute oral exam (external, 7-point scale). The engine's state is validated through the per-exercise release tags (v0.1, v0.2, ...), each green in CI. All commands follow **DuckDB syntax**: any script that runs on the students' engine must run, unchanged, in DuckDB.

### Part 1: Store, copy, select (weeks 1–6, hand-in Oct 22)

**Goal:** a working single-user engine: create a table, load a CSV into the engine's own binary storage, and run filtered scans over it, with the engine logging its own activity in a format it can ingest.

**Required commands:**

```sql
CREATE TABLE trips (city STRING, distance LONG, price DOUBLE);
COPY trips FROM 'trips.csv';
SELECT * FROM trips WHERE distance > 100;
SELECT * FROM trips WHERE city = 'Copenhagen';
```

**Requirements:**

* Column types: `STRING` (ASCII/English only, no Danish/UTF-8 support required), `LONG`, `DOUBLE`. Both numeric types are 64-bit, so the format needs no widening rules and DuckDB maps them straight onto `BIGINT` and `DOUBLE`.
* `COPY <table> FROM '<file.csv>'` converts CSV into the engine's **own binary format**: files split into **partitions (row groups)** with per-column, per-partition **min/max summaries**. Where those summaries are stored (file footer as in Parquet, file header, or the catalog alone) is a team design decision to justify, not a course mandate; the requirement is only that `select` can consult them without reading the column data they describe. One `COPY` per table is sufficient in Part 1: create a table, copy into it once, then run many selects. (Appending with repeated `COPY` arrives in Part 2.)
* **Metadata/catalog:** persistent metadata records, per table, the schema and the list of **files and partitions** that belong to it (plus their min/max summaries). This pointer structure is deliberately introduced now: Part 2's transactions work by atomically re-pointing it.
* `SELECT * FROM <table> WHERE <column> <COMPARISON> <constant>` with `COMPARISON` at minimum `=`, `<`, `>`; the `WHERE` clause may be omitted for a full scan, as in DuckDB.
* **Dogfooding:** the engine writes **CSV log lines** from within its source code (via a standard logging library: SLF4J + Log4j2, set up in week 1) in the suggested schema below. Students load the log with their own engine and analyze it with filters for the report:

```sql
CREATE TABLE logs (timestamp STRING, sessionId STRING, statementNumber LONG, threadId LONG,
                   logLevel STRING, className STRING, logMessage STRING);
COPY logs FROM 'logs/engine.log';
SELECT * FROM logs WHERE statementNumber = 7;
SELECT * FROM logs WHERE className = 'Planner';
```

* The log schema above is a suggested minimum; teams may extend it with typed metric columns (e.g., `durationMs LONG`, `partitionsRead LONG`, `partitionsPruned LONG`); numeric columns are what make `<`/`>` filters useful when analyzing the log with the engine itself.
* **`sessionId`** is a random string generated once per engine run (one run = one executed SQL script from week 4 on). **`statementNumber`** counts the SQL statements inside that session, starting at 1, and is **0** on lines that belong to no statement, never empty, since a `LONG` column cannot parse an empty field when the log is ingested. Being numeric earns its keep immediately: `WHERE statementNumber > 0` separates statement work from engine noise, which no string identifier could do.
* The `className` column costs nothing to fill: SLF4J loggers are created per class, and Log4j2's `%logger{1}` writes the simple class name into every line. It is what lets a plain equality filter isolate one component's lines (all prune decisions are the planner's lines), where substring matching would otherwise be needed, which the course's SQL subset deliberately does not have.
* From week 2 on, every statistic *created* (a partition's min/max, at `COPY` time) and every statistic *used* for a decision (prune-or-read, at `SELECT` time) is its own log line, not just folded into a per-call summary: "observable" means observable in the log, not only in a returned Java object.
* **CSV files in this course carry no header line: line 1 is data, and fields are matched to columns positionally.** This keeps the loop closed: Log4j2 writes log files without a header, so the engine can ingest its own exhaust with no preprocessing step. Note that DuckDB, by contrast, *sniffs* whether line 1 is a header; the guess agrees with the engine on mixed-type data but can differ on all-`STRING` files, where `(HEADER false)` pins it down.
* Measurement ideas for the report: CSV vs. columnar scan throughput; effect of partition size; parse vs. execute time; pruning hit rates from the log itself, now filterable per statement.

**Optional extension:** `SELECT <column_list>` instead of only `SELECT *`.

### Part 2: Deletes and light-weight transactions (weeks 7–9, hand-in Nov 12)

**Goal:** make the engine safely mutable. **Every command is an auto-commit transaction**; no `BEGIN`/`END` needed in the baseline. The design is copy-on-write over immutable partitions, coordinated purely through metadata.

**New commands:**

```sql
DELETE FROM trips WHERE city = 'Aarhus';
COPY trips FROM 'trips_february.csv';   -- repeated COPY into the same table now supported
```

**Requirements:**

* `DELETE FROM <table> WHERE <column> <COMPARISON> <constant>` (same predicate shape as `SELECT`).
* **Copy-on-write deletes:** a delete **rewrites only the affected partitions** (those whose min/max summaries overlap the predicate) into new partitions/files; **original partitions are never modified**: partitions are immutable and idempotent to (re)write. Committing means atomically re-pointing the table's metadata to the new file/partition list. Unaffected partitions are carried over by reference.
* **Snapshots:** a query reads the metadata version that was current when it started; concurrent rewrites never disturb running reads.
* **Repeated `COPY`** appends new partitions and commits them through the same metadata mechanism.
* **Conflicts are the point:** every commit, `DELETE` or `COPY`, races to advance the same table version from N to N+1, since only one writer's atomic swap can claim a given version. The required semantics are the simplest possible: a writer records the version it started from and validates at commit that the table still stands there; if the version moved, the statement aborts. **First committer wins.** The abort is clean, nothing the loser wrote is reachable, and rerunning the statement on the fresh version succeeds. The lecture develops the finer picture: a `COPY`/`COPY` race and most `DELETE`/`COPY` races touch disjoint partitions by construction and could rebase and merge automatically, while only two `DELETE`s rewriting the same original partition are a true conflict. Implementing that distinction is an optional extension, not the baseline.
* **Dogfooding v2:** repeated `COPY` ingests rotated log files, and log retention becomes `DELETE FROM logs WHERE timestamp < '...'`. Exactly-once ingestion is deliberately not implemented: the engine keeps DuckDB's semantics, where re-running a `COPY` appends the file again.
* Optional measurement ideas, no experiment is required in Part 2: delete amplification (bytes rewritten per row deleted); conflict rate over N concurrent writers; snapshot read stability under concurrent writes.

**Optional extension** (Exercise 8): rebase instead of abort on disjoint commits (`COPY`/`COPY`, `DELETE`/`COPY`); two `DELETE`s that rewrite the same original partition still abort. Multi-statement transactions (`BEGIN TRANSACTION;` … `COMMIT;`) are not part of the exercises.

### Part 3: Joins and plan rearrangement (weeks 10–12, hand-in Dec 3)

**Goal:** multi-table joins, and the insight that the internal query plan (AST/operator tree) **can be rearranged using metadata**: join order is a choice, and statistics make it an informed one.

**Required command shape** (implicit-join syntax; at least **four** tables must work, so week 11 has many join orders to choose from):

```sql
SELECT * FROM orders, customers, products
WHERE o_custname = c_name AND o_prodname = p_name;
```

**Requirements:**

* Parser support for table lists and for `AND`-connected predicates; column names stay **unqualified**. A name must resolve to exactly one table of the `FROM` list, so the baseline engine only joins tables whose column names do not clash. Per-table prefixes (`o_`, `c_`, `p_`, `ct_`), the TPC-H convention, make that natural, and DuckDB resolves unqualified names (and rejects ambiguous ones) identically. Qualified names (`<table>.<column>`) and column lists are optional extensions, not the baseline.
* Build a **join graph** from the predicates and execute it as a sequence of binary hash joins (building on Intro DB Lecture 9's implementations), filters separated from join predicates and pushed below the joins; in week 10 the join order is simply the `FROM`-list order.
* **Statistics-driven ordering:** the planner orders joins by the heuristic **smallest expected intermediate result first; avoid explosions.** Which statistics feed the estimate is a team decision to research and defend in the design document. Per-partition row counts are the floor, per-column **NDV (number of distinct values)**, collected during `COPY`, is the recommended step up (e.g., |R ⋈ S| ≈ |R|·|S| / max(ndv(R.a), ndv(S.b))). Lecture 11 surveys the heuristic families and their papers.
* **Intermediate result sizes are logged**, estimated at plan time and actual at run time, one line per executed join, the course's core Part 3 metric and the raw material of the report's benchmark.
* A mechanism to **force a specific join order**: a flag that makes the planner join in `FROM`-list order, so forcing an order means writing the query in that order: no hint syntax to invent, and every script still runs unchanged in DuckDB.
* **Required benchmark for the report:** one 3-way join run under the forced order with the **minimum** intermediate result and the forced order with the **maximum** (the planner "optimizing" the wrong way), plus the optimizer's own pick; compare **end-to-end runtime** and **intermediate result sizes**, both taken from the engine's log, and analyzed with the engine, now using joins: dogfooding v3.
* Measurement ideas: estimated vs. actual intermediate sizes and the engine's own worst estimate; where the estimate breaks and why.

**Optional extensions:** qualified names and table aliases (which also unlock clashing column names and self-joins); `SELECT <column_list>` over joined tables; `GROUP BY` with `min()`, `max()`, `count()`, `sum()`.

---


## At a glance

| Wk | Lecture | Arc | Reading (short) |
|----|---------|-----|-----------------|
| 1 | What we'll build, how we'll work | P1 | Hellerstein et al., *Architecture of a Database System* |
| 2 | Storing data: partitions, statistics, catalog | P1 | Pedersen et al., *Benchmarking Column Statistics for Analytics Query Pruning* |
| 3 | From text to tree: parsing SQL | P1 | *Crafting Interpreters*, chs. 4 - 6 |
| 4 | From tree to rows: executing queries | P1 | CMU 15-445, *Query Processing I*; Jaffray, *Query Engines: Push vs. Pull* |
| 5 | Dogfooding: logging and production testing | P1 | Leach, *Canonical Log Lines*; Yan et al., *Snowtrail* |
| 6 | Benchmarking: design, run, measure, report | P1 report | Raasveldt et al., *Fair Benchmarking Considered Difficult* |
| 7 | Light-weight transactions I: copy-on-write | P2 | Pavlo & Zhang, *The Part of PostgreSQL We Hate the Most* |
| 8 | Light-weight transactions II: conflict resolution | P2 | Brooker, *Optimism vs Pessimism in Distributed Systems* |
| 9 | Testing data systems: concurrency and parallelism | P2 report | *How SQLite Is Tested*; Fowler, *Eradicating Non-Determinism in Tests* |
| 10 | Joins: algorithms and multi-way plans | P3 | Shapiro, *Join Processing with Large Main Memories* |
| 11 | The optimizer: cardinality estimation, join ordering | P3 | Jaffray, *Independence and the Futility of Cardinality Estimation* |
| 12 | What we skipped, where engines go | P3 report | Wehrstein et al., *Bespoke OLAP* |

---

## Lecture-by-lecture

Segment slide counts cover content slides; the title slide, agenda, and transition slides come on top, which lands each lecture in its stated target range.

### Lecture 1 (week 1): What We'll Build, How We'll Work

Arc: the course in one lecture. What the engine is, how the semester works, and the engineering discipline that starts today. 61 slides.

**Segment 1: Welcome and course overview (9 slides)**

* Lecturer, co-lecturer, and TA introductions, with the career stations behind them; the TA's GitHub username, needed when repositories are shared in Exercise 1.
* The intended learning outcomes from the official course description, on one slide.
* In short: we build a database system from scratch. Live demo of the finished reference engine: create a table, copy a CSV file, run a select query, analyze logs, all through a terminal. The point: this is a semester of work, and it fits in one demo.
* Why build from scratch: lots of decision making, trade-offs to understand and discuss, things you implement are things you understand; and the standing question, does AI change that?
* Why an analytical engine and not a full DBMS: a small OLAP engine with immutable partitions, single-statement transactions, and joins; not built or only optionally built: buffer pools, WAL, B-trees, in-place updates, RBAC, encryption, group-bys, window functions, UDFs. Main reason: we want to finish this semester.
* The course outline as a date table: the 12 lecture topics, the no-class weeks (Sep 24, Oct 15, Dec 3), and the project releases and hand-ins (Oct 22, Nov 12, Dec 3).
* Project and exam, from the official course description: three reports or one bundled report, official submission January 11, 2027, individual reports by the hand-in dates recommended; submission of written work plus a link to the repository, group submission of 2 recommended, then an individual 20-minute oral (external, 7-point scale).

**Segment 2: AI policy and working with AI (3 slides)**

* The frame on one slide: during project work, absolutely; during the exam, no.
* The policy: AI is allowed and encouraged, the industry standard in 2026 and too much work without it; any coding agent goes; AI attribution in PRs and reports; but the author owns every merged line and must be able to explain it, and code and tests can be slop, so verify. A lived data point: implementing an exercise takes 15-20 minutes with a coding agent, understanding the code takes 2 hours minimum.
* Working with AI as a lifecycle: design decisions are written down first, AI writes the code and tests, the author validates through PR review; if you cannot explain it, don't merge it; asking AI questions about the code is fair game; the project reports ask for a reflection on AI use.

**Segment 3: How much work is this? (3 slides)**

* The hours, by [ITU's official arithmetic](https://itustudent.itu.dk/Study-Administration-Test/Courses/About-courses/Course-workload): one ECTS is about 27.5 hours of work, so this 7.5 ECTS course is about 206 hours, roughly 10 hours per week from the first day of teaching to the last day of the exam period; contact hours, individual study, group work, and the exam all count, and teaching and project weeks run above the average.
* The Student Activity Budget from the course description: preparation for lectures and exercises 10%, lectures 25%, assignments 60%, exam with preparation 5%; the assignments are where the semester goes.
* The reference implementation, counted at the tag that ships each part. The numbers are cumulative, so each row is the whole engine at the end of that part.

| After | Java main | Java test | Java total | With grammar, scripts, build |
|-------|----------:|----------:|-----------:|-----------------------------:|
| Part 1 (`v0.6`) | 1,296 | 1,079 | 2,375 | 2,827 |
| Part 2 (`v0.8`) | 1,747 | 1,669 | 3,416 | 3,872 |
| Part 3 (`v1.0`) | 2,653 | 2,711 | 5,364 | 6,113 |

* The observations to say out loud: Part 2 is the smallest increment (about 1,050 lines) because copy-on-write reuses the Part 1 structures; Part 3 is the largest (about 2,240 lines) because joins, statistics, and the optimizer each need new operators and new tests; test code overtakes main code by v1.0, the ratio to plan for rather than discover in week 11; the finished engine is about 5,400 lines of Java in 69 files.

**Segment 4: Architecture, from Intro DB to this course (5 slides)**

* Recap from Intro DB Lecture 9: the components of a DBMS on one diagram: Parser and Compiler, Optimizer, Execution Engine, Storage Manager, Buffer Manager, Transaction Manager, File Storage.
* The flow of information through the components: SQL query to query plan to optimized plan to data and file requests to result.
* Which components this course covers and in which project: parsing SQL (P1), the Volcano model (P1), min/max summaries (P1), OLTP vs. OLAP (P1), transactions (P2), join ordering and distinct-value counts (P3); the buffer manager only as an optional optimization.
* The main-components figure from Hellerstein, Stonebraker and Hamilton, *Architecture of a Database System*, as the map of the field.
* Why DuckDB as the reference system: every course command runs unchanged in it, so it is a built-in oracle for differential testing, and it is the system students already used in Intro DB.

A coffee break follows, used to form teams: 2-person teams recommended, each with a team name.

**Segment 5: The engineering toolchain (14 slides)**

* The toolchain is fixed: Java, Maven, JUnit, GitHub; it keeps groups comparable and simulates joining a company's existing tool set.
* Java 25, the latest LTS; its language features, sealed interfaces and switch expressions among them, allowed and encouraged.
* Sealed interfaces plus switch vs. the visitor pattern, on three slides: the visitor as industry tradition (visitor interface, `accept` methods, logic in standalone visitor classes) and the comparison table: boilerplate, adding a new node type, adding a new operation, dispatch expressiveness, extension outside the module.
* Maven: the predefined structure (`src/main/java`, `src/test/java`, `target/`), `pom.xml` as the single build description.
* The minimal `pom.xml` (modelVersion, groupId, artifactId, version) and the practical one: a long list of dependency blocks and plugins, including source generation for lexer and parser.
* The commands of the semester on one table: `mvn clean`, `compile`, `test`, `package`, `verify`, `exec:java`; phases are cumulative; `-B` is batch mode, and `mvn -B verify` is exactly what CI runs; Maven has no `start` goal, the exec plugin fills that role.
* JUnit: `@Test`, assertions with the expected value first, one unit test file per class (`SqlPrinter.java` has `SqlPrinterTest.java`); `@TempDir` for tests that write files.
* Unit vs. integration tests: one Java method in isolation vs. the public API end to end; `*Test.java` under Surefire at `mvn test`, `*IT.java` under Failsafe at `mvn verify`; when a bug is found, reproduce it in an integration test, fix it, expand the unit tests, and commit tests and fix together.

**Segment 6: The GitHub lifecycle (10 slides)**

* GitHub's four roles in the course: documentation (we will look at your code), collaboration platform (team members approve each other's changes), CI pipeline (merging requires green tests), and to-do list (Issues track features and bugs).
* Share the repository with the TA's GitHub account, part of Exercise 1.
* Protect the main branch, rule one: require a pull request with one approving review; short-lived feature branches, drawn as a timeline from `git switch -c` to merge; the `push.autoSetupRemote` tip.
* Live demo: create a feature branch, fix some code, commit, push, open a PR, merge.
* The remaining protection settings: block force pushes and deletions (main's history is append-only; a mistake is undone by a revert commit through a PR), do not allow bypassing by admins, require status checks to pass.
* The three merge methods drawn as commit graphs: merge commit, rebase, squash.
* The comparison table and which to pick: squash keeps main clean, merge records when each PR landed, rebase keeps individual commits on a linear history; tip: restrict the repository to squash merging only.
* CI as one workflow file: `.github/workflows/ci.yml` triggering on pull requests and pushes to main, the Temurin JDK 25 setup, the Maven cache, `mvn -B verify` producing the status check.
* GitHub Issues as the course's ticket system, the same concepts as JIRA, Linear, and Azure Boards: an issue per feature and bug, the issue number in the (squashed) commit message, closing keywords (`Fixes #12`) close the ticket on merge.
* `.gitignore`: build output (`target/`), log files, secrets, large binaries, and IDE noise never enter version control.

**Segment 7: Logging from day one (3 slides)**

* Why logging is extremely useful: the record of what actually happened, the raw material of reproducible test cases, decisions rather than only results, and the poor man's profiler (`durationMs=`, `rowsOut=`); and the log is data, because the engine can ingest it with `COPY`.
* SLF4J and Log4j2: one logger per class, only `debug` and `error`, `{}` placeholders; the MDC carries `sessionId` and `statementNumber`; the pattern layout renders the CSV schema; the suggested seven columns: timestamp, sessionId, statementNumber, threadId, logLevel, className, logMessage.
* How to read logs, twice: with grep (all errors, all planner lines, one session) and with the engine itself (`CREATE TABLE logs`, `COPY`, `SELECT ... WHERE statementNumber = 7`).

**Segment 8: Dogfooding as a design philosophy (2 slides)**

* Dogfooding: using your tool to analyze, debug, and monitor your tool; the engine writes CSV log lines, and CSV is the one format its own `COPY` can read back; the three stages mapped to the parts, shown on the how-to-read-logs slide: load and filter the log (Part 1), re-ingest rotated logs and retire old lines (Part 2), join logs with dimension tables to analyze the optimizer (Part 3).
* Snowhouse at Snowflake, in Snowflake's own words: engineers analyze their own product with their own product, and first-hand experience feeds into designs.

**Segment 9: This week's exercise and reading (3 slides)**

* How exercises and readings work: sheets published as PDF and MD, the MD can go straight into the repo for an AI to implement, the goal is understanding every line; lecturers and TAs answer high-level questions, AI debugs the low-level ones; from week 2, one team gives a 5-minute project status and another a 5-minute review of the reading.
* Exercise 1 and the reading on one slide: form teams, tooling check (Java 25, Maven 3.9, Git, an IDE, a GitHub account), repository, Maven build, SLF4J + Log4j2 writing the CSV log schema with rotation, first unit test on `teamName()`, CI on every PR, branch protection on `main`; the reading: Hellerstein, Stonebraker and Hamilton, *Architecture of a Database System*, sections 1 and 4 required.
* Summary: Java, Maven, JUnit, GitHub, and logging are fixed; the decision trade-offs to understand: unit vs. integration tests, sealed interfaces vs. visitors, merge commits vs. rebase vs. squash, log detail vs. log size.

**Exercise** (detailed handout: *Exercise 1*): form teams; create the repository; Maven project that builds, tests, and runs; SLF4J + Log4j2 writing the CSV log schema with rotation; first JUnit test on `teamName()`; GitHub Actions CI on every PR; branch protection on `main`; one full loop from issue to reviewed merge; release v0.1.

**Reading (paper):** Hellerstein, Stonebraker & Hamilton, [*Architecture of a Database System*](https://courses.cs.washington.edu/courses/cse544/20wi/papers/DBArchitecture.pdf), Foundations & Trends in Databases 1(2), 2007. §1 and §4 required, skim the rest.

### Lecture 2 (week 2): Storing Data: Partitions, Statistics, Catalog

Arc: from CSV to the engine's own binary format. The week students design a file format and defend it. 68 slides; the agenda and the Exercise 2 preview slide return as transitions between segments, with the current topic highlighted.

**Segment 1: Exercise 2 preview (3 slides)**

* Exercise 2 preview as the lecture's map: the three-method storage API (`createTable`, `copyFile`, `select`) annotated with the five topics of the day: catalog storage, CSV parsing, data storage, partition statistics, partition pruning. Logging, value encodings, and byte order are covered in the exercise sheet, not in the lecture.
* No storage libraries: no Parquet, no Arrow, or any other storage library; designing the binary format is the point of the week. Allowed: a JSON library for the catalog (e.g., Jackson); what, how, and where to store metadata is a design decision.
* The design document comes first: `docs/storage-design.md`, written before AI starts coding, decided as a team, merged through a reviewed PR. The decisions: catalog content, storage, and format; binary data format (row-wise, column-wise, mixed); partitioning; statistics and their storage.

**Segment 2: The catalog (5 slides)**

* From DDLs to catalog contents: `CREATE TABLE trips (...)` maps onto `ColumnType`, `ColumnSpec`, and `createTable`; the schema must be persisted in the catalog, which means table metadata survives restarting the engine.
* Catalog contents, course vs. industry: per table, the schema (table name, column names and types) and the list of files with their partitions and partition statistics; table versions arrive in a later project part. Industry catalogs add users, roles, grants, views, UDFs, encryption keys, connector tokens.
* Catalog storage in three real systems: the course engine's `Catalog.json`, DuckDB's binary database file, Snowflake's FoundationDB key-value store; all store table metadata, pointers to files and partitions, and partition stats.
* Metadata in Iceberg + Parquet data lakes, one layered diagram: a catalog (many possible implementations) holding table metadata and RBAC; metadata files (`v42.metadata.json`, manifest list, manifest files as AVRO carrying file min/max stats) holding file pointers and file statistics; Parquet data files holding partition stats and the data.
* The trade-offs, as an open discussion: one catalog file vs. one per table vs. a database; JSON vs. AVRO/Protobuf vs. your own binary format; stats inside the catalog vs. part of the data files vs. a mix.

**Segment 3: CSV, the input side (4 slides)**

* CSV as interchange: everywhere, great tool support, human-readable; slow to scan and underspecified, since quoting, types, encodings, and headers all vary (DuckDB's Pollock-benchmark blog post as the reference on the sorry state of CSV). The course convention: no header, only comma as separator, no quotes or commas in fields.
* Header or no header is a real format decision: a header is self-describing but must be validated against the catalog and cannot be sniffed reliably; without a header, fields match columns by position and the schema lives in the catalog, where it is already authoritative. The engine: no header.
* DuckDB sniffs: it guesses whether line 1 is a header from the types of the first line; on mixed-type data the guess agrees with the engine, on all-`STRING` files it can differ, and `read_csv('trips.csv', header = false)` pins the behavior down.
* Parsing "our" CSV: `BufferedReader` plus `split` is enough because course CSV has no quoted fields; each field converts by the column's declared type (`Long.parseLong`, `Double.parseDouble`, or keep the string); a malformed value fails the whole `COPY`, optionally naming file and line number; no partial loads: either the file is in the table, or it is not.

**Segment 4: Storage models, the full recap from Intro DB Lecture 11 (26 slides)**

* Database workloads on the classic chart (operation complexity vs. read/write focus): OLTP, OLAP, HTAP; the definitions with example queries, OLTP as point select, insert, and update, OLAP as group-by counts and windowed cumulative sums; "online" means the system answers immediately, the 1980s contrast to scheduled mainframe jobs.
* Data in files: tuples stored one after the next, a header with metadata such as tuple count, start offsets, and checksums.
* NSM, the row store, walked through on the `Purchase` example: an indexed OLTP update and an insert cost one index access plus one tuple access; the OLAP counterexample scans all tuples and loads every attribute, more than half of it uselessly. Summary: great for OLTP; terrible memory locality for OLAP scans, and mixed value domains within one file compress poorly.
* DSM, the column store, walked through: the OLAP scan reads only the filter and group-by columns; the OLTP counterexamples pay tuple reconstruction across files on a point query, and deconstruction plus multiple writes on an insert. Summary: great for OLAP, slow for point queries and writes.
* Systems in the wild: row-store databases (PostgreSQL among them) vs. column-store databases (SAP HANA among them); big vendors ship products with both; newer OLAP systems and file formats use hybrid storage models, and Parquet is an open-source file format, not a full database system.
* The spectrum in between, from the 2001 PAX paper (optional reading this week): DSM is good for I/O but pays tuple reconstruction, NSM the reverse; PAX combines both: partition the table row-wise, columnar storage within each partition.
* PAX adoption on one diagram: DuckDB is one file with many partitions, Parquet one or more files with one or more partitions each, other systems one partition per file; all columnar inside the partition.
* PAX summary: better I/O than NSM, cheaper tuple reconstruction than pure DSM because attributes stay close together, practical benefits such as an insert touching only the last partition; used in almost all commercial OLAP systems; pure column stores still win specific scenarios.
* Recap over, who wins: OLTP vs. OLAP, you need both; NSM vs. DSM/PAX, no system can do both.

**Segment 5: Partitions, min/max statistics, pruning (14 slides)**

* The segment opens by announcing the mandatory reading, a DBTest 2026 workshop paper; the material that follows is its background.
* Where data and stats live in three analytical systems, the slide the design discussion returns to: DuckDB, one file with partitions and stats inside; Snowflake, many `.fdn` data files with the stats in a metadata file; Parquet, one or more partitions per file with stats in each file.
* From files to partitions: table rows stored as tuples in a file behind a header (the `Product` example); a table's rows partitioned into partitions (also called row groups), stored as a single file or as multiple files; the prompt for the exercise: think about the partition size in your engine, make it configurable, and know the trade-off.
* Partitioning happens during insertion, which is the moment to collect statistics: min/max indexes per column per partition, stored e.g. in the file footer (Parquet's choice).
* Pruning at compile time: the query optimizer decides which partitions to skip based on the query predicate; in the engine for all three operators `=`, `<`, `>`.
* The min/max visualization, the lecture's workhorse: each partition is a horizontal min-to-max line over the value domain, a predicate is a vertical line, and a partition can be pruned exactly when the line does not cut it. Worked through for `productname = 'Cola'` (two of three partitions pruned) and `= 'Hot Tea'` (nothing pruned, though no row matches).
* Sorting changes everything: the same table sorted by `productname` gives non-overlapping ranges and perfect pruning for both predicates; layout is a pruning decision.
* Min/max indexes in the wild: the most widely used partition statistic (DuckDB, Snowflake, Parquet, Oracle); Snowflake prunes 99.4% of partitions (Zimmerer et al., *Pruning in Snowflake*, SIGMOD 2025), yet 45.5% of the partitions still scanned contain no qualifying tuples, and 18.8% could be pruned with better statistics for equality predicates and IN lists: the numbers that motivate this week's reading.

**Segment 6: The mandatory reading, presented (7 slides)**

* The reading is this year's DBTest workshop paper, presented by an author: how well do different column statistics prune, under varying workloads, data distributions, and cardinalities?
* Contributions: a micro benchmark built from real-world use cases; the result that 10-100x larger metadata can be beneficial; an initial set of guidelines for selecting stats on insert.
* The use cases behind the benchmark: sensor networks sometimes send outdated data, widening a partition's min/max range; data migrations misrepresent nulls as default dates such as 1970-01-01 or 9999-12-31.
* The benchmark design: `SensorData(MeasurementTime, SensorID)`, one billion rows (20 GB), 8,192 rows per partition (122,071 partitions); MeasurementTime sorted, unsorted, or with outliers in every 10,000th row; SensorID cardinality 100 to 100,000; point and range queries.
* The statistics analyzed, each on top of the min/max baseline: min/max clusters, dictionaries (hash sets), Bloom filters.
* The results, one experiment per slide: sorted data with outliers, where min/max clusters encode the gaps well; sorted data, where plain min/max is already optimal; unsorted high-cardinality data, where large Bloom filters win.

**Segment 7: Summary (1 slide)**

* The lecture's design space as one table of trade-offs: catalog (one file vs. many files vs. a database; JSON vs. AVRO/Protobuf vs. own format; stats inside vs. outside), data storage (n-ary vs. columnar vs. PAX; one file per database vs. per table vs. many per table), statistics (min/max only vs. other stats; partition size as pruning power vs. metadata size).

**Exercise** (detailed handout: *Exercise 2*): implement the storage core (data format writer/reader with partitions and min/max summaries, `CREATE TABLE` with persistent catalog metadata, `COPY` for CSV, and select with a simple predicate) as plain Java functions: no parsing or query input yet, with unit tests for individual methods plus integration tests for end-to-end scenarios.

**Reading (paper):** Pedersen et al., *Benchmarking Column Statistics for Analytics Query Pruning*, DBTest'26 workshop at SIGMOD 2026, presented in the lecture by an author, motivated by the Snowflake pruning numbers.
*Optional (paper):* Ailamaki, DeWitt, Hill & Skounakis, [*Weaving Relations for Cache Performance*](https://www.vldb.org/conf/2001/P169.pdf), VLDB 2001: the PAX paper behind the storage-model recap.

### Lecture 3 (week 3): From Text to Tree: Parsing SQL

Arc: SQL text becomes a typed, validated AST, and nothing executes yet. 51 slides; the front-end pipeline slide (SQL text, `SqlParser.parse`, `List<Statement>`, `Binder.bind`, `List<BoundStatement>`, `SqlPrinter.print`, SQL text again) returns as the transition before the parsing, binding, and pretty-printing segments, and the three-step ANTLR slide (grammar; code representation and parsing; iterating the parse tree) returns before each step.

**Segment 1: Stand-up and Exercise 2 recap (2 slides)**

* Agenda: stand-up, Project 1's grammar, Exercise 3 as text to tree and back, then lexing, parsing, binding, pretty-printing.
* The 5-minute stand-up questions: in what format is your catalog, in what format is your data, what problems did you encounter?
* Exercise 2 recap on the three-method storage API (`createTable`, `copyFile`, `select`), annotated with last week's five topics: catalog storage, CSV parsing, data storage, partition statistics, partition pruning.

**Segment 2: Exercise 3 preview and the Project 1 grammar (4 slides)**

* Exercise 3 preview as the lecture's map, the front-end pipeline: SQL text becomes AST objects through `SqlParser.parse`, bound AST objects through `Binder.bind`, and SQL text again through `SqlPrinter.print`.
* The Project 1 grammar on one slide: three statements (`CREATE TABLE`, `COPY ... FROM`, `SELECT`), three column types (`STRING`, `LONG`, `DOUBLE`), only `SELECT *` with no column lists, an optional `WHERE` with no conjunctions yet, three comparison operators (`=`, `<`, `>`); the four example statements are the ones from the exercise sheet.
* Special symbols: single-quoted strings only, `--` comments, `;` terminators; keep it simple and understand the grammar, and it still runs in DuckDB.
* How the grammar grows later, so nobody over-builds today: Project 2 adds `DELETE FROM ... WHERE`; Project 3 adds table lists and conjunctions (`AND`).

**Segment 3: Lexer and parser, the two stages (3 slides)**

* The lexer groups characters into tokens; a token is a "rich" substring carrying a token type, the lexeme, the line number, the character position, and potentially more.
* The example `SELECT * FROM trips WHERE distance > 100;` tokenized over two slides: `SELECT`, `STAR`, `FROM`, `IDENTIFIER(trips)`, `WHERE`, `IDENTIFIER(distance)`, `COMPARATOR(>)`, `LONG_LITERAL(100)`, each with line and character; the quiz: which token did the slide forget? The semicolon.
* How a lexer works, in one line: split by whitespace, match keywords, special characters, and lists of characters.
* The parser turns the token list into `List<Statement>`, for the example a `SelectStatement` with a table name and a predicate; how: a grammar plus parsing.

**Segment 4: Step 1, the grammar (14 slides)**

* The three parsing steps with the ANTLR parser tool: the grammar, the code representation and parsing, iterating the parse tree.
* Context-free grammars: a set of rules of the form head `:` body, where the head is a single nonterminal and the body is a list of nonterminals, terminals, and enhanced-notation symbols (`|`, `( )`, `+`, `*`, `?`).
* Grammar rules, enhanced notation, and the shortened grammar, all on the breakfast example from *Crafting Interpreters* chapter 5: nonterminals refer to other rules, terminals are tokens; pipe picks any alternative, parentheses group, `*` repeats zero or more, `+` one or more, `?` zero or once.
* Two Mentimeter quizzes: which of six breakfast strings are in the language, and which of five one-line grammars generate `really really really crispy bacon`.
* The `select` rule annotated: `select : SELECT STAR FROM IDENTIFIER (WHERE predicate)? ;` with head, body, nonterminal, terminals, and the optional group; `[...]` as a character set, not in the book, e.g. `[a-z]`.
* An example ANTLR grammar for `SELECT` on one slide: grammar name, parser rules (`select`, `predicate`, `literal`), lexer rules for keywords, `STAR`, `COMPARATOR`, `IDENTIFIER`, and the three literal tokens; keyword rules must precede `IDENTIFIER`; as written it parses upper-case keywords only, and `caseInsensitive = true` matches any casing.
* SQL specifics 1, case-insensitive keywords: `select` and `SELECT` are the same keyword; identifiers keep their case, `Trips` and `trips` are the same table only if the engine says so, because name resolution is the engine's decision, not the grammar's; DuckDB matches identifiers case-insensitively, and matching exactly accepts less, which the engine is allowed to do; in ANTLR, `options { caseInsensitive = true; }` affects how rules match.
* SQL specifics 2, keywords vs. identifiers: `SELECT` matches both the keyword rule and the identifier rule; the longest match wins (maximal munch, chapter 4 of the reading), so `SELECTED` is one identifier, not `SELECT` plus `ED`; on a tie the rule listed first wins, which is why `SELECT` must not be swallowed by `IDENTIFIER` and why rule order matters.
* SQL specifics 3, literals defined by spelling, as a table: `12` is a `LONG_LITERAL` and a Java `Long`, `12.0` a `DOUBLE_LITERAL` and a `Double`, `'12'` a `STRING_LITERAL` and a `String`; the sign of `-1` and `-1.5` is part of the token. Out of scope: escaped quotes inside string literals, since SQL doubles the quote (`'O''Brien'`) rather than using backslashes.
* Comments and whitespace are skipped: `LINE_COMMENT` and `WS` rules with `-> skip`; the lexer recognizes them but the parser never sees them, so the parser cannot preserve a comment and the printer never restores one.
* Statements, scripts, and `EOF`: `script : (statement ';')+ EOF ;`; a script is one or more `;`-terminated statements, and `EOF` is what makes trailing garbage (`SELECT * FROM trips; banana`) an error; without it ANTLR happily stops at the first thing it cannot match.

**Segment 5: ANTLR and step 2, the parse tree (8 slides)**

* ANTLR (ANother Tool for Language Recognition) is a parser generator: a `.g4` grammar file describes a language's syntax as a set of rules, and ANTLR generates Java source code that parses text in that language.
* The ANTLR steps: you write the grammar file (`Sql.g4`) with parser rules and lexer rules; ANTLR generates a lexer class (text to tokens), a parser class (tokens to parse tree, with one `...Context` class per rule such as `SelectContext`), and a visitor interface; you write the semantics by extending the base visitor and overriding the methods for the rules you care about, because ANTLR only recognizes structure.
* The parse tree as ANTLR's intermediate representation: a tree of objects mirroring the grammar's rule structure, built by the parser as it consumes tokens, one node per rule invocation.
* Building blocks: for `select`, `predicate`, and `literal`, ANTLR produces `SelectContext`, `PredicateContext`, and `LiteralContext`, each a subclass of `ParserRuleContext`, which implements `ParseTree`.
* Two kinds of nodes: rule nodes (`ParserRuleContext` subclasses, internal, one per rule match) and terminal nodes (`TerminalNode`, leaves, one per matched token).
* The example tree for `SELECT * FROM trips WHERE distance > 100`: a `SelectContext` with five terminal children and a `PredicateContext`, which holds the column identifier, the comparator, and a `LiteralContext` around the `LONG_LITERAL`.
* Accessing values: each context class exposes accessor methods matching the rule's elements; `ctx.IDENTIFIER()` returns the terminal node for the table name, `ctx.predicate()` the `PredicateContext`, or `null` if the optional group did not match.
* Why "intermediate": the parse tree sits between raw text and the domain objects; it is lossless with respect to grammar structure, so it stays tied to concrete syntax, and generic, because it knows that a `select` rule matched with these children and nothing about a `SelectStatement`.

**Segment 6: Step 3, visitors build the AST (6 slides)**

* Back to the parser slide: the token list becomes `List<Statement>`, and the visitor is the missing piece.
* ANTLR visitors: the parse tree only knows `SelectContext`, `PredicateContext`, and `TerminalNode`; something has to walk the tree and translate it into the domain's `SelectStatement` and `Predicate`, and that is the visitor's job.
* The generated visitor interface: one `visitX` method per parser rule (`visitSelect`, `visitPredicate`, `visitLiteral`), declared on `SqlSelectVisitor<T>`, named after the grammar.
* The generated base visitor: `SqlSelectBaseVisitor<T>` implements the interface, and every method defaults to visiting its children and nothing else; you extend it and override only the rules you want logic for.
* Constructing a record from the parse tree: a `SelectBuilder extends SqlSelectBaseVisitor<Statement>` whose `visitSelect` reads the table name from `ctx.IDENTIFIER().getText()`, builds the predicate only if `ctx.predicate()` is present, and returns a `SelectStatement` record that implements the sealed `Statement` interface.
* The example continued, the whole pipeline in a `main`: `CharStreams.fromString` into the lexer, a `CommonTokenStream` into the parser, `parser.select()` for the tree, and `tree.accept(builder)` for the statement.

**Segment 7: Binding (5 slides)**

* Parsing only checks shape: the example parses fine regardless of whether a `trips` table exists, whether it has a `distance` column, and whether `100` has the column's type; the parser has no way to know, and binding is where those errors surface.
* The binder's checks for `SELECT`: the table exists; if there is a `WHERE`, the column exists and the constant's Java type matches the column type exactly (`String` for `STRING`, `Long` for `LONG`, `Double` for `DOUBLE`), so `WHERE distance = 'x'` is a binder error.
* The binder's checks for `COPY` and `CREATE TABLE`: for `COPY` the table exists, and whether the CSV file exists is execution's concern; for `CREATE TABLE` a non-empty column list with no duplicate names, and whether the table already exists is left to execution, where the check can be made atomically; in a single-user engine without parallelism the binder could check it too. The rule: shape problems are the binder's, existence races are execution's (lecture 4).
* Example binding 1, a switch over sealed classes (compare to lecture 1): the sealed `Statement` interface permits the three statement records, the sealed `BoundStatement` interface permits their bound counterparts, and `bind(Statement, Catalog)` is one exhaustive `switch` dispatching to `bindCreateTable`, `bindCopy`, and `bindSelect`.
* Example binding 2, the `bind*` methods: `bindSelect` looks the table up in the catalog, expands `*` into the table's columns, and binds the predicate if present; `bindPredicate` looks the column up and calls `requireType`, a `switch` over the column type with `instanceof` checks against `String`, `Long`, and `Double`, throwing `IllegalArgumentException("type mismatch: ...")` with no coercion.

**Segment 8: Pretty-printing and summary (2 slides)**

* Pretty-printing as another switch, in the `PrettyPrinter` class over `BoundStatement`: `CREATE TABLE` from the bound table's name and column list, `COPY` with the quoted file path, `SELECT * FROM` with the rendered `WHERE` clause; helper methods do the rest.
* Summary, lexing vs. parsing vs. binding: errors at each stage look different, the lexer's `unexpected character $`, the parser's `mismatched input FORM, expecting FROM`, the binder's `unknown table tripz`; why parsing and binding are separate steps: the split keeps both simple and testable, parser tests need no catalog, binder tests need no grammar details.

**Exercise** (detailed handout: *Exercise 3*): the SQL front end as text processing only, with no execution wiring yet (that is week 4). ANTLR grammar via the `antlr4-maven-plugin`; AST as records over a sealed interface, reusing week 2's `ColumnSpec`/`ColumnType`/`Comparison`; error listener that throws with line and column; binder against the catalog through a new read-only `schema(table)` accessor; pretty-printer with the round-trip property `parse(print(s)) = s`; malformed-input tests; DuckDB acceptance spot-checks.

**Reading (blog-book):** Nystrom, *Crafting Interpreters*, chs. [4 *Scanning*](https://craftinginterpreters.com/scanning.html) and [5 *Representing Code*](https://craftinginterpreters.com/representing-code.html) (free online): the lexer and maximal munch in chapter 4, grammar notation and the visitor pattern in chapter 5, the machinery the lecture's slides draw on and ANTLR generates for you.

### Lecture 4 (week 4): From Tree to Rows: Executing Queries

Arc: bound ASTs execute; the engine gets operators, a planner, and a front door. 57 slides as built; the agenda slide returns as the transition before each segment, code slides show the reference implementation simplified to Part 1 (no snapshots, no versions, no joins), and the two operator quizzes run on Mentimeter. Running example throughout: the golden data from Exercise 2 sorted by distance with `maxRowsPerPartition = 2`, four partitions numbered 0 to 3 with distance ranges 12 to 31, 88 to 95, 140 to 187, and 210 to 299, and the query `SELECT * FROM trips WHERE distance > 100`, which reads partitions 2 and 3 and returns 4 rows.

**Segment 1: Stand-up and recap (3 slides)**

* Agenda: stand-up and exercise recap, from tree to rows (executing queries), operator tree, Volcano vs. other execution models, planning, executing.
* The 2-minute stand-up, teams on stage: summarize your parser and binder, what errors are you logging, what problems did you encounter?
* Exercise 2 recap: the three-method storage API (`createTable`, `copyFile`, `select`), with no connection to last week's SQL yet.
* Exercise 3 recap: the front-end pipeline, SQL text to `List<Statement>` through `SqlParser.parse`, to `List<BoundStatement>` through `Binder.bind`, and back to SQL text through `SqlPrinter.print`; validated and typed, and nothing executed.

**Segment 2: Exercise 4 preview (5 slides)**

* The pipeline gets two new boxes, plan and execute: parse and bind exist since last week, the right half is this week's work, and the output is rows.
* What changes in the code base. New: the `Operator` interface with `ScanOperator` and `FilterOperator`, the `Planner` (pruning moves here) with a `Plan` record holding `ScanStats`, and the `Executor` running parse, bind, plan, execute. Changed: `Engine.main` becomes the SQL front door, and `select(...)` keeps its week 2 signature but plans and drains a pipeline internally. Unchanged: the Exercise 2 integration tests; when they are green, the refactor is done. Exercises are released incrementally on purpose, so that refactoring is practiced.
* The Exercise 2 API stays the API of the storage layer: `CREATE TABLE` and `COPY` have no operator tree, the executor calls `createTable` and `copyFile` directly; only `SELECT` gets a tree; `select()` calls plan and execute and remains only for testing the refactor, removable once v0.4 is tagged.
* Exercise 2's `select()` next to Exercise 4's: the first prunes, reads, filters, and returns; the second calls plan and execute and returns the result. Same API, same tests, different implementation.
* How Exercises 2, 3, and 4 connect: `CREATE TABLE` goes parse, bind, `createTable()` and changes the catalog; `COPY` goes parse, bind, `copyFile()` and adds files and partition statistics; `SELECT` goes parse, bind, plan, execute and outputs rows. The Exercise 2 tests call the three methods, the Exercise 4 integration tests call the whole pipeline.

**Segment 3: Operator tree (18 slides)**

* What to compute vs. how to compute it: the bound statement says what (table `trips`, filter `distance > 100`), the physical plan says how (which partitions to open, which operators, in which order).
* The example table on one slide: the golden data in four partitions with the distance min and max of each.
* The operator tree for the `SELECT`: `Filter(distance > 100)` over `Scan(trips, partitions 2, 3)`, rows flow up; without a `WHERE`, a bare `Scan` over partitions 0 to 3. Each node produces rows, each parent consumes them. Note the pruned partition list in the scan.
* It really is a tree (wait for Part 3): a join query puts a `HashJoin` over a `Filter(Scan(trips))` and a `Scan(cities)`; each child can be arbitrarily deep, and in practice trees reach 1000+ nodes.
* The operator interface: `open()` prepares, `next()` returns one row in schema column order or `null` when exhausted, `close()` releases what was held and writes the summary log line; every operator implements the same three methods.
* History of the iterator model: Graefe, *Volcano, An Extensible and Parallel Query Evaluation System*, IEEE TKDE 1994 (optional reading); two design goals, extensibility through the uniform iterator interface and parallelism through the exchange operator (lecture 9); still the default mental model of PostgreSQL, MySQL, and SQLite.
* Pull-based dataflow as a sequence diagram: the executor calls `open()` on the filter, which calls `open()` on the scan; each `next()` at the root walks down, the scan reads a row, the filter tests `140 > 100`, the row streams up; `null` when the partitions are exhausted; `close()` cascades. The root pulls, demand propagates down, rows stream up; no operator holds more than the row it is working on.
* `ScanOperator`: holds the partition list handed in by the planner, reads the next partition when the current one is exhausted, returns `null` when all are; logs `partitions` and `rowsOut` in `close()`.
* `FilterOperator`: pulls from its child, returns the row only if the predicate matches, returns `null` when the child has no more matching rows; logs `rowsIn` and `rowsOut`.
* Properties of operators, memory usage: constant memory processes rows on the fly, linear memory scales with the input or with the number of distinct keys and needs buffering, and when data exceeds RAM an operator must spill to disk at a large I/O cost.
* Properties of operators, blocking behavior: a non-blocking operator emits rows immediately, for low first-row latency; a blocking operator, a pipeline breaker, must consume all of its input before its first output row and freezes everything downstream.
* Quiz 1 on Mentimeter: memory usage and blocking behavior of scan and filter. Scan is linear in one partition and non-blocking; filter is constant and non-blocking.
* `ProjectOperator` for `SELECT city, price FROM trips`: assembles a new array with only the requested columns, one row in, one row out.
* `DistinctOperator` for `SELECT DISTINCT city FROM trips`: keeps a set of seen rows and emits a row only if it is not a duplicate.
* `SortOperator` for `SELECT * FROM trips ORDER BY city`: reads and sorts all rows of its child in `open()`, then returns them from memory.
* Quiz 2 on Mentimeter: the same two properties for scan, filter, project, distinct, sort, and `max()`. Project is constant and non-blocking, distinct linear and non-blocking, sort linear and blocking, `max()` constant and blocking.
* Draining the tree: a default `rows()` method on the `Operator` interface opens, loops over `next()` until `null`, and closes in `finally` so the summary log lines are written even when a read fails halfway. Whoever holds the root drains the whole tree without knowing its depth; week 2's `select(...)` becomes plan, then `plan.root().rows()`.
* Testing an operator without a database: a `TestListOperator` in `src/test` serves rows from a list, so `FilterOperator` over it is a pure unit test with no files, no catalog, no `@TempDir`; `ScanOperator` is the one operator that needs partitions, tested with the lists it is handed, including the empty list.

**Segment 4: Volcano vs. other execution models (7 slides)**

* What Volcano costs: a virtual call per row per operator (one million rows through three operators is three million `next()` calls), a branch the CPU cannot predict and a return value the JIT cannot keep in a register, tuple-at-a-time interpretation, and on the JVM boxing, since rows are `Object[]`. Mitigations: vectorized execution, push-based execution, query compilation.
* Vectorized execution: `next()` returns a vector per column instead of one row, so the call overhead amortizes over the batch; the filter becomes a tight loop over a primitive array producing a selection vector; DuckDB uses vectors of 2048 values, small enough for the cache, big enough to amortize. It changes the operators and not the plan shape, the planner, or the statistics.
* Push-based execution: producers drive, consumers receive, operators become loops that call downstream; DuckDB started pull-based ("Vector Volcano") and moved to push in 2021 because parallel execution was hard to express when every operator had to be asked. This week's reading, Jaffray's *Query Engines: Push vs. Pull*, shows both models as two short JavaScript programs.
* Query compilation: HyPer (Neumann, VLDB 2011) generates the tight loop for the query, compiles it with LLVM, and runs it, so interpretation disappears; the operator tree exists at plan time and not at run time; the trade is compile latency and hard-to-debug code against the fastest per-row path. Kersten et al. (PVLDB 2018): neither compiled nor vectorized dominates, both are far ahead of tuple-at-a-time.
* From push to compilation on Jaffray's example: the push-based program with `Scan`, `Select`, `Map`, and `Distinct` callbacks next to the single loop it unrolls into; push-based query compilation results in simpler code.
* Comparison table, pull (Volcano) vs. pull (vectorized) vs. push (vectorized) vs. compiled: calls per row, memory per operator, code complexity, who drives, parallelism (exchange operators baked into the plan for pull, Graefe SIGMOD 1990; morsel-driven with the plan unchanged for push, Leis et al. SIGMOD 2014), and stopping early for `LIMIT` (stop calling `next()` vs. a signal back up the push chain vs. a flag tested in the loop).
* Products on a pull/push by row-at-a-time/vectorized/compiled grid: our engine is pull and row-at-a-time, DuckDB was pull vectorized before 2021 and is push vectorized today, Vectorwise is pull vectorized, HyPer and Spark Tungsten are compiled; the remaining cells are rare.

**Segment 5: Planning (12 slides)**

* Exercise 4 preview once more: parsing and binding (last week) and execution (the previous segment) are covered, and somebody has to build the plan: the planner.
* What a planner does, visual: the catalog (table schema, partition list, min and max per column, later row counts and NDVs) and the bound statement go in, the physical plan, a tree of operators, comes out.
* What a planner does, textual: input a bound statement (what), output a physical plan (how), answered from the catalog and never from the data. The questions: which operators in which tree; what to read (partitions, files, or index; Selinger et al., SIGMOD 1979, called it access path selection, we call it pruning); which algorithm per operator; which order (the join order, Part 3, and where a filter sits); how much (estimated rows and cost, which decides the middle three). Names differ: PostgreSQL's planner/optimizer, DuckDB's logical planner, optimizer, and physical plan generator, Snowflake's compiler.
* Planning in Exercise 4, as a table of the five questions now vs. later: `Filter(Scan)` or a bare `Scan` now, `HashJoin` nodes and a projection later; the pruned partition list now, the same list at a pinned version in Part 2; nothing to choose now, which side of a hash join builds in lecture 10; one table now, the join order from statistics in lecture 11; `ScanStats` now, estimated rows next to actuals in lecture 11. Planning in Exercise 4 is two things, the physical plan and the pruned partition list, and `Plan(root, scanStats)` is exactly those two.
* From bound statement to operator tree: the `BoundSelect` (table `trips`, where `distance > 100`) becomes `Scan(trips, partitions 2, 3)` under `Filter(distance > 100)`. Built from the inside out: the scan first, because `FROM` names what every other clause works on; every further clause wraps the tree built so far; the root is whatever was wrapped last, and the root is all the executor holds.
* Building the tree, inside out, as code with two gaps: `plan(BoundSelect)` creates the scan with a partition list still to be decided, wraps a filter if there is a `WHERE`, and returns a `Plan` with the `ScanStats` still to be filled. Two lines per clause: build the operator, make it the new root; an absent clause leaves the tree as it was. `ColumnPredicate.of(schema, where)` builds the resolved predicate. A new clause is two more lines and one operator class; the optional column-list extension is exactly `root = new ProjectOperator(root, columns)`.
* Larger queries, the planner recurses: a statement with a derived table and an `IN` subquery has three query blocks; `plan` calls itself for every nested block, and the result stands where a leaf would, a `SemiJoin` over a `HashJoin` over scans and a filtered subtree.
* Where did the pruning go: week 2's `select` as pseudo-code interleaves two decisions in one loop, `canMatch` on min and max, which needs metadata only, and `matches` on rows, which needs the data. The Volcano scan has no predicate, so the first decision has to happen before the scan exists.
* Decide from metadata, then read data: pruning needs the min/max summaries and never the column data, so it belongs at plan time in the planner. The planner's job for `SELECT ... WHERE`: look up the partitions in the catalog, compare the predicate against each partition's min and max with the helper unit-tested in Exercise 2, keep the partitions that may match, build `Filter(Scan(table, survivingPartitions), predicate)`; without a `WHERE` all partitions survive and the plan is a bare `Scan`.
* Disentangle min/max matching and row matching: the `ColumnPredicate` record (column index, type, comparison, constant) answers both questions, `canMatch(range)` for the planner with a range from the catalog and `matches(row)` for the filter with a row from the scan.
* The planner, Part 1 version, as code: `plan` reads the partition count from the catalog, resolves the predicate once, prunes with it, builds the scan and wraps the filter, and returns the plan with `ScanStats(total, read, pruned)`; `partitionsToRead` walks the column ranges, asks the predicate `canMatch` for each, logs `decision=READ|PRUNED` per partition, and returns the survivors. One method builds the operator tree, the other computes the pruned partition list.
* The refactor visible in the log: the same `decision=` lines before and after, with `className` moved from `StorageEngine` to `Planner`, followed by the scan's and filter's summary lines; the decision lines now come before any data file is opened.

**Segment 6: Executing (5 slides)**

* The executor: `run(sqlText)` parses the script once, then for every statement increments `statementNumber`, puts it in the MDC, and executes; every statement goes through bind, plan, execute in that order; the first error stops the run, since an exception leaves the loop.
* The switch over statements: `execute` logs the SQL, binds, and switches over the bound statement: `BoundCreateTable` calls `createTable`, `BoundCopy` calls `copyFile`, `BoundSelect` plans, drains the tree with `rows()`, prints each row as CSV, and logs `rowsOut`, `partitionsRead`, and `partitionsPruned`; every case ends with a summary log line with `durationMs`. The same switch as lecture 3's `Binder.bind`, one more time.
* `statementNumber` finally counts in the log: a session is one run of the engine over one script under one random `sessionId`; the executor increments the counter before each statement, the first statement is 1, engine start and stop stay at 0, and the 0 is put back when the script is done; `WHERE statementNumber = 3` reconstructs one statement's whole story, `WHERE statementNumber > 0` picks out everything statement-related. One full log excerpt on the slide, from `engine started` to `engine stopped status=0`.
* The front door: no arguments prints the team name and usage, one argument is a SQL statement, two arguments are `-f` and a path to a script; rows go to stdout, console log and errors to stderr; the data directory is `data/` under the working directory, in `.gitignore`; the three `mvn -q compile exec:java` forms on the slide; week 5 packages the engine as a JAR with a launcher script.
* DuckDB as a differential oracle: the same `q.sql` unchanged through both engines, `ours.csv` from the engine and `theirs.csv` from `duckdb -csv -noheader`, then diff; the cheapest correctness check. Known differences: exponent notation for very large or small doubles (Java `1.0E10` and `1.0E-5`, DuckDB `10000000000.0` and `1e-05`), and DuckDB's CLI prints an error and continues while the engine stops, both exiting with status 1.

**Segment 7: Summary (1 slide)**

* Summary: plan vs. execute, decisions that need metadata (pruning) happen in the planner, work that needs data (scanning, filtering) happens in operators; Volcano's `open`, `next`, `close`, one row per call, `null` at the end, every operator the same, which is what makes them composable and testable; the executor numbers statements and stamps the MDC; the front door prints rows on stdout to diff against DuckDB; foreshadowing Part 3, the planner rearranges plans to optimize join queries. Pull vs. push vs. materialized is in the CMU notes, row-at-a-time vs. vectorized vs. compiled in Jaffray, both mandatory reading.

**Exercise** (detailed handout: *Exercise 4*): bound ASTs execute: text → tree → result. Volcano-style `Scan` and `Filter`; pruning moves to the planner, which consults the catalog's min/max summaries and hands `Scan` only the surviving partitions; planner and executor wiring `parse → bind → plan → execute`; the SQL front door with headerless CSV on stdout; front-door end-to-end test in CI; week 2's `select` reimplemented on the pipeline with its integration tests passing unchanged.

**Reading (lecture notes + blog):** CMU 15-445/645, [*Query Processing I*](https://15445.courses.cs.cmu.edu/fall2024/notes/13-queryexecution1.pdf), lecture notes, Fall 2024, about eight pages: iterator, materialization, vectorized; Jaffray, [*Query Engines: Push vs. Pull*](https://justinjaffray.com/query-engines-push-vs.-pull/) (blog): pull and push as two short programs.

### Lecture 5 (week 5): Dogfooding: Logging and Production Testing

Arc: the loop closes. The engine's log becomes data that the engine reads, and release engineering turns logs, metrics, and production queries into the safety net for shipping. 47 slides as built; the agenda slide returns as the transition before each segment, with logging, monitoring and alerting, rolling releases, and release testing grouped under release engineering. Both readings are discussed openly with the class: the pros and cons of canonical log lines, and the Snowtrail paper from three questions, with the discussion points in the speaker notes. Running example of the logging segment: a table `trips` with the prices 10.5, 9.0, and 12.0 and the query `SELECT * FROM trips WHERE price > 9.5`.

**Segment 1: Stand-up and recap (4 slides)**

* Agenda: stand-up and exercise recap; planner repeat from last lecture; release engineering with logging, monitoring and alerting, rolling releases, and release testing and production testing; outlook and summary.
* The 2-minute stand-up: summarize your engine implementation, which operators did you implement, which problems did you run into?
* Exercise 2 recap: the three-method storage API (`createTable`, `copyFile`, `select`) and its parts: catalog storage, CSV parsing, data storage, partition statistics, and partition pruning.
* Exercise 3 recap: SQL text to `List<Statement>` through `SqlParser.parse`, to `List<BoundStatement>` through `Binder.bind`, and back to SQL text through `SqlPrinter.print`.
* Exercise 4 recap: a full although very limited database engine; SQL text goes through parse and bind (Lecture 3) and plan and execute (Lecture 4) to output rows.

**Segment 2: Planner repeat and expression trees (12 slides)**

* What a planner does, repeated from Lecture 4: five questions answered from the catalog and metadata and never from the data: which tree, what to read, which algorithm, which order, and how much, the estimates that decide the other four. Metadata may sit in the catalog and inside a data file. The Project 1 planner answers two of them: `Filter` over `Scan`, and the pruned partition list.
* From bound AST to operator tree: `distance > 100` prunes partitions 0 and 1 before a file is opened, and the scan is handed partitions 2 and 3 without the predicate; the tree is built from the inside out, and the root is all the executor holds.
* Building the tree, inside out, as code: `plan(BoundSelect)` prunes with the min/max statistics if there is a `WHERE`, creates the scan as the leaf, and wraps the filter as the new root; two lines per clause, and an absent clause leaves the tree as it was.
* A more complicated bound AST: `SELECT DISTINCT city, price FROM trips, cities WHERE city = name AND distance > 100 AND country = 'DK' ORDER BY price` becomes `Sort` over `Distinct` over `Project` over `HashJoin(city = name)` over two filtered scans; it can still be modeled as one bound statement that holds lists of tables, filters, joins, and columns.
* The `WHERE` clause is a tree: `And`, `Or`, and `Not` take expressions as operands, so `where` holds one node and the depth is unbounded; in Java, a sealed interface `Expr` with one record per node type. So far the course's SQL has one comparison; later in the course, conjunctions arrive as a flat tree with one top-level `AND`, and the grammar has neither `OR` nor `NOT`.
* Every operand is an expression: `Compare(Expr left, Comparison comparison, Expr right)` with the records `Arithmetic`, `Column`, `Constant`, and `Subquery`; `distance > 100`, `price > distance * 2`, and `price > (SELECT max(price) FROM trips)` as three trees.
* Pruning walks the tree: `canMatch(partition, where)` as a recursive switch, walked once per partition against that partition's min and max. `AND` requires every operand to match, `OR` at least one; `NOT` prunes nothing, and only column vs. constant is pruned. Arithmetic, column vs. column, and subqueries are read; smarter logic is possible, such as evaluating simple arithmetic.
* From expression tree to operator tree: the three-conjunct `WHERE` becomes a cascade of three filters over the pruned scan, with the `NOT` rewritten by De Morgan into `distance <= 250 OR price <= 400`.
* Generic translation of expressions: first the whole `WHERE` becomes one `Filter(where)` that evaluates the expression tree per row with a recursive eval, which works for any expression the grammar allows. Then rewrite rules each replace one pattern with an equivalent tree: split conjunction, push filter below join, filter to join predicate, normalize (push `NOT` down, fold constants), and prune. In practice, there are many more rules.
* When the AST really is a tree: a derived table in `FROM` and an `IN` subquery give three query blocks in one statement; two fields of block 1 hold whole statements, which makes the AST a tree rather than a record of lists of names. SQL nests in `FROM`, in `IN` and `EXISTS`, as a scalar subquery operand, and in `WITH`.
* The planner recurses: `Planner.plan()` calls itself once per nested block, and the root it gets back stands exactly where a scan would; every block prunes its own tables from its own expression, so `country = 'DK'` can never touch a partition of `trips`; the executor still drains only the root with `rows()`.
* Planning wrap-up: planning so far is the physical plan and the pruned partition list; in practice, it also recurses over the AST, applies rewrite rules, orders the plan, and chooses algorithms. The table of the five questions in Exercise 4 vs. later in the course, repeated from Lecture 4.

**Segment 3: Logging (8 slides)**

* Dogfooding: using your tool to analyze, debug, monitor, and test your tool. The engine writes CSV log lines to `engine.log`; `COPY logs FROM 'logs/engine.log'` and `SELECT * FROM logs WHERE ...` read them back.
* Dogfooding in the industry: Snowhouse, the Snowflake account that Snowflake uses internally with the functionality customers use. It captures every click, every query, every customer interaction, and every payment; engineers analyze query behavior and performance, PMs prioritize feature requests, analysts prepare quarterly roll-ups (Snowflake blog, 2021).
* Why logging is useful: the record of what actually happened, otherwise the program is a black box; it catches bugs and gives a reproducible test case; it shows decisions taken, not just results; it is the profiler, since every operator may log `durationMs=` and `rowsOut=`; and the log is data that the engine ingests with `COPY`.
* Log analysis use cases: debugging, usage analysis, performance monitoring (not in real time), security auditing, and capacity planning.
* Debugging 1, the symptom: a differential test fails, DuckDB returns 2 rows and the engine returns 0; no exception, no `ERROR` line, exit status 0. Without a log, rerun in the debugger and hope the wrong result appears again; with a log, `SELECT * FROM logs WHERE statementNumber = 3`.
* Debugging 2, the log narrows it down: the planner pruned the only partition, and its reasoning is on the line, `max=9.0 < 9.5`. The planner is right given its input; `min=10.5 max=9.0` is the impossible part. The statistic was computed when the partition was written, so follow it to `WHERE statementNumber = 2`.
* Debugging 3, the log says why: the `COPY` lines show `price` compared as `STRING` although it is declared `DOUBLE`, and as strings `"10.5" < "12.0" < "9.0"`. An engine bug in the `COPY` path, fixed with a regression test and unit tests for all comparisons. Statistics logged where they are created and where they are used make the log the engine's memory of its own reasoning.
* Canonical log lines (Leach, Stripe, 2019), the mandatory reading: every request emits one long line at its end that pulls its key telemetry into one place; modules decorate a shared context, and a middleware writes the line when the request finishes, even on failure; the example line from the blog. Pros and cons discussed with the class, with the points in the speaker notes: fast and cheap queries without joining lines and cheap long-term warehousing, vs. duplication with the detail lines, field names that are hard to change once teams rely on them, and no line when a request hangs or the process is killed.

**Segment 4: Monitoring and alerting (7 slides)**

* Telemetry: near real-time insights, faster than logs but only for monitoring and alerting. The pipeline: the engine (or any other app) reports to a collector (OpenTelemetry), which stores into a time-series database (Prometheus), later exported to a data warehouse (Snowflake or your engine); a dashboard (Grafana) and alerting software (PagerDuty) sit on top.
* Reporting a metric in Java: an OpenTelemetry `LongCounter` from a meter, incremented once per query. A counter is usually all you need, sometimes a gauge; the rate comes later in the pipeline, e.g., `rate(queryCounter[1m])` in Prometheus.
* Counters vs. gauges: a counter with `rate()` measures the velocity of events over time (queries per minute, errors today), a gauge the instantaneous state (memory used, cache size).
* Dashboards: a Grafana example dashboard.
* What a dashboard shows: latency percentiles per statement type (p50, p95, and p99 of `durationMs`), throughput (statements, rows in and out per minute), error rate (`ERROR` lines per minute by type), and saturation (partitions read vs. pruned, heap, file sizes).
* Alerts: the PagerDuty app on a phone, with the alert typically fired by Grafana.
* Alerts, PagerDuty, and on-call rotations: an alert rule is a query with a threshold; Grafana Alerting or Alertmanager fires, and PagerDuty routes the page to whoever is on call. On-call is a one-week rotation with a primary, a secondary, and an escalation policy; the paged engineer opens the alert and the logs around its timestamp; after the incident, a blameless postmortem with action items, explained to the customer. Alert fatigue is the failure mode: an alert nobody acts on is deleted, not muted.

**Segment 5: Rolling releases (4 slides)**

* The release pipeline: commits with green unit and integration tests in GitHub; continuous integration every 4 to 24 hours; a QA deployment built by CI that continuously runs test workloads; a release artifact cut by the QA team once a week; a pre-prod deployment that runs production-like workloads; then production for test accounts (no customer jobs yet, but test workloads like Snowtrail), early accounts, major accounts, and VIP accounts; the old version is deleted once no jobs run on it.
* Two versions online in parallel: a load balancer (e.g., Nginx) routes each request by its request token and the user mapping. The catalog holds the topology (which servers run which version at which IP address) and the user mapping (which users go to which version). The same pattern runs Google, Facebook, and other big web apps.
* Schema changes in the catalog: the catalog is shared by several code versions, so schema changes must predate code changes. A schema change ships in release N, the code that needs it in release N+1 at the earliest, and every release reads what its predecessor and its successor wrote.
* Schema changes, an example: release N adds a nullable `ndv` column that N neither writes nor reads; in N+1, `COPY` writes it, and the planner falls back to min/max when it is null. Removing a column takes three releases: stop reading, stop writing, drop. Never rename a column, change a type, or drop something the previous version still reads in one release, or a rollback becomes impossible. The engine's catalog file is the same kind of metadata store.

**Segment 6: Release testing and production testing (2 slides)**

* Tests during the release pipeline: the same pipeline with the testing steps highlighted, from unit and integration tests through the QA and pre-prod deployments to the production test accounts that run Snowtrail. The earlier account groups also test the new version for the later ones.
* Testing as dogfooding: Snowtrail (Yan et al., DBTest 2018), the mandatory reading. Synthetic tests check what you thought of, production queries check what actually happens; Snowflake in 2018 ran tens of millions of queries per day with a weekly release. Discussed openly from three questions: why Snowflake can and a database on premise cannot; which queries, and how to rerun them safely; and when a difference is a regression and when it is noise. The speaker notes hold the discussion points: query history, multi-tenancy, and elastic compute, plus time travel and the weekly release; baseline and target runs, workload selection with Query2Vec and k-means, isolated compute, and privacy through an injected hash aggregation; wrong results, new errors, and performance regressions verified by reruns, with non-deterministic queries excluded and streaming mode against skips and false positives; testing features on production queries changes how Snowflake prioritizes projects; differential testing against DuckDB as the course's counterpart, similar in shape but without dogfooding.

**Segment 7: Outlook and summary (2 slides)**

* Exercise 5 preview: package the engine with a `./engine` script; ingest and analyze your own logs with your own engine, which is dogfooding; understand and clean up the code; design the experiment for next week's report: what to vary (x axis), what to measure (y axis), and the hypothesis (the graph you expect), with the procedure written down and executed this week or next week.
* Outlook and summary: next week is benchmarking and the write-up of Report 1. The planner transforms the AST from the parser into an operator tree for the executor and answers which tree, what to read, which algorithm, which order, and how much. Release engineering as four trade-offs: logging vs. monitoring, canonical log lines vs. per-event log lines (or both), synthetic tests vs. customer workloads, and a cloud service vs. software in a box (e.g., DuckDB or your engine).

**Exercise** (detailed handout: *Exercise 5*): the engine ingests and analyzes its own log. `mvn package` shades one runnable `engine.jar` with a launcher script; `CREATE TABLE logs` plus one snapshot `COPY` of the live `engine.log`; analyses by `sessionId`, `statementNumber`, and `logLevel` through the engine's own front door; single-step one statement end to end in the debugger; delete methods without engine callers; `docs/experiment-design.md` written before the first measurement.

**Reading (blog + paper):** Leach, [*Fast and flexible observability with canonical log lines*](https://stripe.com/blog/canonical-log-lines) (Stripe Engineering, 2019); Yan, Jin, Jain, Viglas & Lee, [*Snowtrail: Testing with Production Queries on a Cloud Database*](http://shrjain.github.io/papers/snowtrail-testing-with-production-series-on-a-cloud-database.pdf), DBTest '18 (with SIGMOD), 2018.

### Lecture 6 (week 6): Benchmarking: Design, Run, Measure, Report

Arc: the report week's lecture. Performance claims need method. The lecture follows one comparison, our engine vs. DuckDB, from a first try to a figure a reader can cite, and checks it against the reading's pitfalls after each part. 48 slides as built. The agenda slide returns as the transition before each segment. Several slides are adapted from Computer Systems Performance 2026 (Tözün & Khan), lectures 4 and 6. The numbers of the comparison are measurements of the reference engine and DuckDB v1.4.5 with 10 threads on an Apple M5 (24 GB, macOS 27, OpenJDK 27, `-Xmx4g`), on the query `SELECT * FROM trips WHERE distance > 900`.

**Segment 1: Stand-up (1 slide)**

* The 2-minute stand-up: summarize your Exercise 5, does your engine read its own log? Your experiment design: what do you vary, what do you measure, and what do you expect? Which problems did you run into?

**Segment 2: Fair benchmarking and benchmark types (7 slides)**

* Our first try, questioned: the first chart of our engine vs. DuckDB (one run per engine at 100 MB, the wall clock of a script, with the query, the data, and the conditions unstated). What did the timer include, how many runs per bar, the same machine, file, heap, and day, did every engine return the same rows, could anyone rerun it? Until these have answers, a chart is an anecdote, and the professor's own chart fails these questions too. From here on, one comparison that improves after every part of the lecture.
* The reading, *Fair Benchmarking Considered Difficult*: the conflict of interest ("the worse the state of the art system does, the better the authors' system looks"), license terms that forbid publishing benchmarks (the DeWitt clause, since 1983, hence "DBMS-X"), and benchmarketing.
* Who is the fastest? Three comparisons from the reading (TPC-H scale factor 1, Query 1, one thread): MariaDB is both the slowest and the fastest system, because MariaDB* stores numbers as `DOUBLE` instead of `DECIMAL`, which TPC-H allows. Without the full setup, no reader could find out.
* The eight pitfalls of the reading in one table, each with what goes wrong and how to avoid it: non-reproducibility, failure to optimize, apples vs. oranges, overly-specific tuning, cold vs. hot runs, cold vs. warm runs, ignoring preprocessing, and incorrect code. Every pitfall returns as a tag on the slide that teaches it.
* Micro vs. macro benchmarks: question, workload, examples (Pedersen et al. from Lecture 2 vs. TPC-H, TPC-DS, ClickBench), strength (clean attribution vs. comparability), and trap (measuring an artifact vs. systems tuned for the benchmark). Our comparison is a microbenchmark.
* TPC-H, what it stresses and what it hides: 8 tables, a data generator, 22 queries, the common language since 1999; choke points (Boncz et al.); uniform, independent columns, the same assumptions an optimizer makes, so TPC-H flatters estimators.
* Real vs. synthetic workloads: real data shows what does happen (Snowtrail, Snowset, Redset, your own log) but is hard to get and to vary; synthetic data tests what could happen, controllable and reproducible with a seed, but maybe not representative.

**Segment 3: Designing an experiment (12 slides)**

* Picking workloads, from *Alice in Wonderland*: if you do not know your goal, any benchmark will do. The goal comes first, then the question, a hypothesis written down before the run, a scripted procedure with a fixed seed, runs, and numbers that confirm, refute, or raise a new question.
* Which goal would you trust? Unclear ("see how our engine behaves"), clear ("how query time grows with the file size"), and biased goals ("show that we beat team X's engine", or picking the queries where sorting on `COPY` wins without reporting the losing cases).
* From the question to the axes: sweep one dimension widely, pin everything else and state it. One answer for our comparison: file sizes from 1 to 100 MB on the x axis, the median query time of 5 runs on the y axis.
* Which hypothesis says more? Vague statements vs. a relation with a threshold: "doubling the file size doubles the engine's query time".
* Sketch your curve first: both engines on paper, before anything runs (more than doubles, doubles, less than doubles, stays the same).
* Same query, same size, different data: on clustered data our engine skips about 90% of the partitions, on random data none, about 2 s vs. 9 s; describe the data, not only its size.
* Where the timer sits: JVM start and class loading cost about 0.3 s. At 1 kB, 285 ms on the wall clock and 4 ms on the engine's own timer: at that scale the wall clock measures the JVM (pitfall 3.3).
* Cold, warm, and hot runs: five runs in one process at 100 kB, run 1 at 20 ms (class loading and the JIT), runs 2 to 5 at 10 to 12 ms. Report cold and hot runs separately, or discard run 1 explicitly, never silently; a truly cold run drops the OS caches (pitfalls 3.5 and 3.6).
* Five runs, which number? Snowflake's `SHOW ROLES`, five runs from Hansen, Tözün & Hentschel (TPCTC 2025): the mean of 1466 ms matches no run, the median of 559 ms hides two regimes, min to max shows that something is going on. Report the median and the spread.
* Repetitions and spread: at least 5 runs per point; if the spreads of two configurations overlap, the difference is not a finding; percentiles with many runs; pin the heap and use an idle system.
* Check 1, our comparison against the design pitfalls, and our chart after the design part: swept from 1 to 100 MB, 5 runs per point, the query and the data named.

**Segment 4: Running and measuring (5 slides)**

* A fair comparison? Machine and OS, JVM and heap, the other system's version and settings, the engine's commit, the generator and its seed, the script; keep every run, check results before timing them. Threads: ours runs on 1, DuckDB on all 10 by default.
* Something is off: DuckDB with 1 thread is as fast as with 10, because the script also timed writing 455,520 rows, almost all of DuckDB's 300 ms.
* The query alone: a new `queryMs` field on the engine's `SELECT` log line (the time until the rows are in memory) and DuckDB's `.mode trash`; now the data and the threads both show.
* Check 2, our comparison against the running pitfalls (3.1, 3.5, 3.6, 3.8, and the threads), and our chart after running: the query alone, conditions under the chart, rows checked before timing.

**Segment 5: Reporting: figures, tables, text (11 slides)**

* What's wrong with this graph, three slides: no axis titles or units, milliseconds and partitions on one axis, an axis starting at 850, two figures with different scales, a line between categories, eight unmarked lines in 6 pt text.
* Four rules for every figure and table: label every axis with quantity and unit, readable at print size, a number and a caption that says what one bar represents, and every figure cited from the text by its number.
* Anatomy of a figure: Figure 1 of our comparison, with its caption, spread, axes, and the sentence that cites it ("DuckDB's query takes about 440x less time than ours").
* Log scales: on a linear axis the small files are invisible; use a log scale when values span orders of magnitude, and say so on the axis.
* What's wrong with this table: two units in one column (every ratio off by 1000x), false precision, one number per cell, rows in no order, no number and no caption.
* What's wrong with this paragraph: "as can be seen in the figure below", "significantly faster" without a test, "scales well" from one file size, "99.9998% faster" built on the unit error.
* Claim, evidence, explanation: the five questions a results paragraph answers (claim, evidence, explanation, verdict, limits) and the wording rules.
* Negative and null results are results: "no measurable difference at 1 ms timer resolution" is a finding; never change the hypothesis after the run.
* Our chart after reporting: a number, a caption, readable text, a citing sentence.

**Segment 6: Our comparison, before and after (2 slides)**

* The experiment design in one table: question, axes, data, query, procedure, conditions, hypothesis.
* Before and after: the first try next to Figure 1. Partly confirmed: from 10 to 100 MB, ten times the data takes 7.9 times as long (112 to 882 ms), but a fixed cost of about 20 ms dominates the small files; DuckDB stays below the 1 ms timer.

**Segment 7: Outlook and summary (2 slides)**

* Questions for your experiment design, to answer in `docs/experiment-design.md` before running Exercise 6: goal and expectation, sweep and pin, timer and runs, a rerun from one script, the pitfalls that apply, and the expected figure with its caption and citing sentence.
* Outlook and summary: a number worth believing (design, run, compare, report) and benchmarking as trade-offs: real vs. synthetic workloads; wall clock, engine timer, or the query alone; cold vs. hot runs; median and spread vs. the mean; a figure vs. a table vs. a sentence.

**Exercise** (detailed handout: *Exercise 6*): ship Part 1, a write-up week, not a feature week. The experiment designed in week 5 is run as designed: data from a committed script with a fixed seed, conditions stated, numbers from the engine's own log, at least 5 executions per point. The report (5–7 pages) submitted via LearnIT: architecture (about 2–3 pages), measurements (about 2–3 pages), reflections (about 1 page) including an AI-usage reflection. Optional five-minute demo. Tag `v0.6`. **Part 1 hand-in Oct 22.**

**Reading (paper):** Raasveldt, Holanda, Gubner & Mühleisen, [*Fair Benchmarking Considered Difficult: Common Pitfalls in Database Performance Testing*](https://hannes.muehleisen.org/publications/DBTEST2018-performance-testing.pdf), DBTest '18 (with SIGMOD), 2018, the same workshop and year as last week's Snowtrail.
*Alternative (paper):* Boncz, Neumann & Erling, [*TPC-H Analyzed: Hidden Messages and Lessons Learned from an Influential Benchmark*](https://homepages.cwi.nl/~boncz/snb-challenge/chokepoints-tpctc.pdf), TPCTC 2013. *Reference (book):* Jain, *The Art of Computer Systems Performance Analysis*, Wiley, 1991.

### Lecture 7 (week 7): Light-Weight Transactions I: Copy-on-Write

Arc: Part 2 opens. Three real systems show three grains of copy-on-write, update in place shows the alternative, and the course engine's catalog learns versions. 49 slides as built; the agenda slide returns as the transition before each segment. The running example of every system is one table `users (ID, Name)` with six rows (Pinar, Veronika, Dovile, Zoi, Martin, Eleni) and the same three DMLs: load, `insert` Kasper, `delete` Zoi (plus an `update` Martin to Omar in PostgreSQL). Partitions hold 3 rows. All system outputs are real: DuckDB v1.5.2, PostgreSQL 16 in Docker with `pageinspect` and `pg_waldump`, and the reference engine at tags `v0.6` and `v0.7`.

**Segment 1: Project Part 2 (1 slide)**

* Project 2 in one slide: the engine safely supports multiple and concurrent DMLs. `DELETE` rewrites the affected partitions and commits by re-pointing a versioned catalog, repeated `COPY` appends through the same commit, every statement is an auto-commit transaction that reads the snapshot current at its start, and when two writers race for the same table version the first committer wins; dogfooding adds rotated logs with repeated `COPY` and retires old lines with `DELETE`. The three weeks (Exercises 7, 8, 9) and the hand-in on Nov 12, a 3 to 5 page report via LearnIT.

**Segment 2: Repeat: storage models (3 slides)**

* The example CSV and storage models as serialization: a file is just an array of bytes, written row-wise (NSM), column-wise (DSM), or column-wise per partition (PAX); discussion of pros and cons, with the NSM, DSM, and PAX trade-offs in the speaker notes.
* Different PAX implementations, discussed: DuckDB, one file with many partitions (embedded, no metadata service, cheap local random writes); Snowflake, one file per partition (built for S3, compute separated from storage, a transactional metadata service anyway); Parquet, many files with many partitions each (an exchange format from the Hadoop world, files that describe themselves).

**Segment 3: Copy-on-write in Snowflake (8 slides)**

* Load: the query engine reads the CSV and writes two immutable data files in PAX format plus metadata entry M1 (added files, deleted files, min/max per file).
* `insert` adds a file and metadata (M2); `delete` adds(!) a file: the remaining rows of the affected file are copied into a new file, and M3 marks the old file as deleted, with tightened min/max.
* After three DMLs: 4 data files and 3 metadata entries, all stored in the cloud.
* Query optimization via pruning (load the latest committed metadata, compute the scan set, prune by min/max), versioning and time travel (`AT (TIMESTAMP => ...)` reads the metadata committed before that time), and a tangent on bad pruning: predicates on unsorted columns prune nothing; a different data layout (sorting) or different statistics (Bloom filters) would help.

**Segment 4: Copy-on-write in DuckDB (6 slides)**

* One database file plus a write-ahead log, a checkpoint after every DML: a commit appends to the WAL; the checkpoint writes partitions and metadata into free blocks and then writes the inactive one of two database headers (the commit point of the checkpoint). The header logic and when checkpoints run are in the speaker notes.
* `insert` adds partition 3 at the checkpoint; `delete` only marks the row id as deleted in the metadata, Zoi stays in the block, and min/max is not tightened.
* After three DMLs: one file, three partitions, one live metadata version; old metadata and blocks become free space, so there is no time travel.
* Immutability: copy-on-write (Snowflake) vs. merge-on-read (DuckDB's deletes), compared on delete, update, read, write cost, and read cost; Helland's "write amplification vs. read perspiration" in the notes. DuckDB mixes both: deletes are marks, inserts and updates rewrite blocks at the checkpoint.

**Segment 5: Copy-on-write in PostgreSQL, the mandatory reading (8 slides)**

* One file per table of 8 KB pages, rows stored row-wise; every tuple carries `xmin` and `xmax`. The WAL in `pg_wal` is flushed to disk at commit, page 0 lives in shared buffers and is written back in place later.
* `COPY` fills page 0 from its end; `INSERT` adds a tuple into the free space of the page, which changes in place; `DELETE` only sets `xmax`; `UPDATE` sets `xmax` on the old tuple and writes a full copy with a new `xmin`, linked by `ctid` (a HOT update, because the table has no index).
* After four DMLs and `VACUUM`: 8 tuples, 6 visible; `VACUUM` frees the dead tuples, moves tuples 6 to 8, and the file stays 8 KB. When and how `VACUUM` runs is in the notes.
* The four problems of Pavlo & Zhang: version copying, table bloat, secondary index maintenance (HOT needs no indexed column changed and the new version on the same page), and vacuum management.
* Snowflake vs. DuckDB vs. PostgreSQL, a summary table: insert, delete, update, read, write cost, read cost, atomicity, and old versions. PostgreSQL is copy-on-write per row.

**Segment 6: Immutability vs. update in place (6 slides)**

* Why not simply overwrite the bytes? The same `update` on a row-wise page: 'Omar' fits where 'Martin' was, a longer name overwrites the next row. What goes wrong and the fix for each: pages with slots, a write-ahead log, and locks or old versions in an undo log, one slide each.
* Step 1, pages and a buffer pool: find the row, read the page, lock it, overwrite the bytes, mark it dirty, append a log record, release the lock, write the page back later; the slot array keeps addresses stable.
* Step 2, the write-ahead log: a page goes to disk only after the log records that changed it; a commit means the log records are on disk while the table file may still hold the old bytes; pages may go to disk before or after the commit, so recovery redoes and undoes; torn pages.
* Step 3, readers and old versions: option 1, locks (a reader waits for the writer's commit); option 2, an undo log with an undo pointer per row (InnoDB, Oracle), which is multi-versioned like Snowflake, DuckDB, and PostgreSQL.
* Differences in six rows: bytes to delete one row, where a change lands, a reader during a write, atomicity and recovery, old versions and time travel, cloud object stores.
* Real-world systems: in place (InnoDB, Oracle, SQL Server, Db2, SQLite), copy-on-write rows (PostgreSQL), immutable files with copy-on-write (Snowflake, Iceberg, Delta Lake, Hudi, ClickHouse mutations, the course engine), and immutable files with merge-on-read (DuckLake, deletion vectors, ClickHouse lightweight deletes, Vertica).

**Segment 7: Changes to the catalog (7 slides)**

* Exercise 7, what changes in the code base: new (the `DELETE` grammar rule, `DeleteStatement`, `TableVersions`, `Snapshot`, `StorageEngine.delete()`, `docs/transactions-design.md`), changed (the sealed `Statement`, the binder, `Planner.partitionsToRead()` for pruning and the rewrite set, `Catalog.Table` with a version, `version=N` in the log), unchanged (the data file format).
* The catalog after Part 1 (`v0.6`): the real `catalog.json` and `users.dat` (partitions at byte offsets 8 and 63); one partition list per table.
* What changes in the catalog (`v0.7`): `Catalog.Table` gains a `version` and holds only the newest version on disk; in memory, `TableVersions` maps every committed version number to its immutable partition list; a new version copies the list, not the partitions; `catalog.json` is written once, when the engine closes.
* `COPY`, `COPY`, `DELETE`: four versions of `users` next to `users.dat`, real output with offsets 8, 63, 113, and 131; the rewritten partition is appended and takes the old one's place in the list, which stays in the file.
* Snapshot logic for reads: `snapshot()` pins the newest version and its partition list; a `SELECT` that pinned version 2 still reads Zoi after the `DELETE` commits version 3 (real output from a small driver).
* Commit logic for writes: `commit()` as one `putIfAbsent` of `base + 1` into a `ConcurrentHashMap`; the four steps of every write (pin, rewrite set, append, commit; a `COPY` skips the rewrite set), shown for a `DELETE`, with the rewrite set as the partitions whose min/max may hold a match, the new partition invisible until step 4, and a `DELETE` that matches nothing stopping after step 2; Snowflake, DuckDB, and PostgreSQL commit differently, the engine inserts one key into a map.
* Design decisions in the reference engine: versioning, commit, snapshot, retention (every version until exit), rewrite set (a partition without a match is carried over), no new version for a `DELETE` that matches nothing, partitions appended to the table's data file, the newest version on disk at close.

**Segment 8: Summary and outlook (1 slide)**

* Copy-on-write per system (Snowflake writes new files for `DELETE` and `UPDATE`; DuckDB marks deletes and rewrites changed blocks at the checkpoint; PostgreSQL sets `xmax`, copies the whole row for an `UPDATE`, and cleans up with `VACUUM`); update in place needs a write-ahead log plus locks or an undo log. This week: `DELETE`, repeated `COPY`, and a versioned catalog (`v0.7`); next week: Light-Weight Transactions II: Conflict Resolution. Trade-offs: NSM vs. DSM vs. PAX (repeat), copy-on-write vs. merge-on-read, copying a file vs. a block vs. a row version, immutable partitions vs. overwrite in place.

Planned for this lecture but not built: the engine's `DELETE` in detail (the rewrite set as the complement of pruning, carry or copy a "maybe" partition, delete amplification, a `DELETE` that changes nothing), retention policies, dead bytes and compaction, and upgrading and downgrading persisted state. Lecture 8 picks up orphaned bytes, because conflicts produce them.

**Exercise** (detailed handout: *Exercise 7*): `DELETE`, copy-on-write, and a versioned catalog, single-writer this week. `docs/transactions-design.md` written before code; the grammar grows `DELETE`, and the sealed AST turns the addition into a compiler-generated to-do list; the rewrite set as the complement of pruning, untouched partitions carried by reference; a versioned catalog with atomic commits, `SELECT` pinned to the last committed version; repeated `COPY`; `version=N` on every summary log line. Tag `v0.7`.

**Reading (blog post):** Pavlo & Zhang, [*The Part of PostgreSQL We Hate the Most*](https://www.cs.cmu.edu/~pavlo/blog/2023/04/the-part-of-postgresql-we-hate-the-most.html), April 26, 2023: how PostgreSQL stores row versions compared with MySQL and Oracle, and the four problems that follow.

### Lecture 8 (week 8): Light-Weight Transactions II: Conflict Resolution

Arc: Lecture 7 gave every table versions and every write one atomic commit, with one writer at a time. Now two writers run at once on the same `users` table. Without concurrency control, one of them silently loses its work. The engine can coordinate at the last minute (optimistic) or at the start (pessimistic); Snowflake, DuckDB, and PostgreSQL each chose differently, the reading shows the same choice outside databases, and the race becomes a test that needs no threads. 41 slides as built; the agenda slide returns as the transition before each segment. The running example is Lecture 7's: `users (id, name)` with 3 rows per partition, `DELETE FROM users WHERE name = 'Zoi'` racing `COPY users FROM 'kasper.csv'`. All outputs are real: the reference engine at tag `v0.8` (or a `v0.8` build with one change, where a slide says so), DuckDB v1.5.2, and PostgreSQL 16.14 in Docker.

**Opening (1 slide)**

* Nobel Peace Prize winners who resolved conflicts (1976, 2008, 2019), as the hook for conflict resolution.

**Segment 1: Lecture 7 recap in one slide (1 slide)**

* The four versions of `users` next to `users.dat` (offsets 8, 63, 113, 131); every write takes three steps (pin and rewrite set, append partitions, commit with `putIfAbsent(base + 1, partitions)`); a `COPY` skips the rewrite set, and a `DELETE` that matches nothing creates no version. In Exercise 7, one writer ran at a time.

**Segment 2: Concurrent DMLs: what can go wrong (7 slides)**

* Two writers, one table: the `DELETE` and the `COPY` both arrive at version 1; readers are not the problem, because a `SELECT` holds its snapshot. An example order in two steps: the `DELETE` pins and appends its survivors at @113, the `COPY` pins, appends Kasper at @148, and commits version 2 first. Discussion: what should the `DELETE`'s commit do?
* No concurrency control (`put` instead of `putIfAbsent`), with a two-minute exercise: all four outcomes, two of them correct (the serial orders) and two of them lost updates (Zoi is back, or Kasper is gone).
* Lost updates are silent: both statements report success, and the only trace in the log is two statements claiming `version=2`.
* Quiz, which write statements conflict: four pairs (`COPY`/`COPY`, `DELETE`/`COPY`, two `DELETE`s with different rewrite sets, two `DELETE`s with the same one). Answer: two correct solutions, strict (every pair blocks, required in Exercise 8) and relaxed (only writers that rewrite the same partition block, the optional extension); at row granularity, as in PostgreSQL, even pair 4 could run.

**Segment 3: Concurrency control, optimistic (6 slides)**

* Two ways to coordinate writers: optimistic (assume rare conflicts, validate at commit, the loser aborts and reruns; Kung & Robinson 1981) vs. pessimistic (assume conflicts, lock at the start, others wait; two-phase locking, Eswaran et al. 1976).
* OCC in the engine, sync at the last minute: `TableVersions.commit()` validates and commits in one `putIfAbsent`, and `v0.8` names the conflict with a `ConflictException` and one `ERROR` line. The race in the log: two thread ids, one `version=2`, one `ERROR` line.
* OCC step by step: the `DELETE` aborts cleanly, @113 is orphaned (35 bytes, like a crash before the commit), and the rerun pins version 2 and commits version 3. Three places to rerun: the user, the client, or the database itself.
* A second race, bytes in the data file: an append that measures the file size and then appends lets two writers record the same offset; the winner's entry points at the loser's bytes, even with `putIfAbsent` in place. The fix: reserve the bytes with `getAndAdd` on the file's tail, so no schedule can give two writers the same bytes; simpler alternatives are `synchronized` around measure and append, or one file per partition.

**Segment 4: Concurrency control, pessimistic (4 slides)**

* PCC in the engine: a `ReentrantLock` per table, taken before the pin and held to the commit. Step by step: the `COPY` waits, then runs; no abort, no orphan, no rerun, but the `COPY` waited for a `DELETE` on another partition.
* Recap, OCC vs. PCC in the engine (coordination, waste, the append race, what the caller sees, long vs. short statements, deadlocks); Brooker's first-order trade-off and Agrawal, Carey & Livny (1987).
* Strict or relaxed, optimistic or pessimistic: two independent choices, when to coordinate and how fine a conflict is.

**Segment 5: Concurrency control in real systems (5 slides)**

* Snowflake: optimistic, with a pessimistic retry. Work runs without locks on new files; the commit briefly locks the table and compares write sets; a loser is recompiled on the newest version, holding the table lock from its start, so it cannot starve.
* DuckDB: optimistic, row by row (real output for the quiz pairs plus a same-row pair); appends never conflict, and the conflict surfaces at the write: `Conflict on tuple deletion!`.
* PostgreSQL: pessimistic, row by row (real output under READ COMMITTED); the row lock lives in `xmax`, and after the wait the second `DELETE` re-checks the row and deletes nothing.
* Three systems and our engine: the quiz pairs answered by Snowflake, DuckDB, PostgreSQL, and `v0.8`; all read from snapshots and differ only in how writers meet. Database systems with pessimistic writers (SQLite, InnoDB, Oracle, SQL Server, Db2, PostgreSQL), with optimistic ones for contrast.

**Segment 6: Optimism and pessimism beyond databases, the mandatory reading (5 slides)**

* Brooker's post: optimistic assumptions avoid or delay coordination, pessimistic ones require or seek it; for each assumption, say what happens when it is wrong.
* Example 1, caches: a TTL (pessimistic) drops the hit rate to zero during a long outage; serving stale items (optimistic) keeps answering with arbitrarily old data.
* Example 2, OCC and locking: the second-order feedback loop, where more writers in flight cause more conflicts, which cause longer waits or more retries.
* Example 3, leases: a lock that expires, a blend of pessimism and optimism.
* Beyond the reading, the same choice everywhere: version control, object stores (S3 conditional writes), and Java in one JVM; the optimistic side always rests on compare-and-swap.

**Segment 7: Testing the race without threads (2 slides)**

* Exercise 8 testing: a package-private `beforeCommit` hook in `StorageEngine`, a no-op in production, marks the moment between the work and the validation.
* The race in one thread: a JUnit test whose lambda runs the `COPY` inside the `DELETE`'s commit, which forces the schedule of the example order every time.

**Segment 8: Summary and outlook (1 slide)**

* Lost updates and colliding appends, strict vs. relaxed rules, optimistic vs. pessimistic coordination, the three systems, and a race as a deterministic test. This week: Exercise 8 (`v0.8`); next week: Testing Data Systems: Concurrency and Parallelism, and Exercise 9, the Part 2 report. Trade-offs: optimistic vs. pessimistic, strict vs. relaxed conflicts, abort and retry vs. wait.

Planned for this lecture but not built: the Delta Lake close-read (the previous reading), why the relaxed answer is correct (replaced partitions vs. rewrite sets, snapshot isolation at row grain), what a one-thread test cannot catch (a check-then-act commit, left to Lecture 9), merge semantics for overlapping `DELETE`s, atomic catalog writes on disk with a temporary file and a rename, crash windows and recovery, and the `BEGIN`/`ABORT`/`END` extension.

**Exercise** (detailed handout: *Exercise 8*): concurrent writers and conflict detection. Base-version validation at commit; `ConflictException`, first committer wins; a `beforeCommit` hook makes the two-writer race a deterministic test on one thread, and two latches with a timeout on every await test it on real threads; snapshot reads verified without threads by interleaving a `DELETE` with an open scan; optional extension: rebase instead of abort for disjoint commits. Tag `v0.8`.

**Reading (blog post):** Brooker, [*Optimism vs Pessimism in Distributed Systems*](https://brooker.co.za/blog/2023/10/18/optimism.html), Oct 18, 2023: optimistic and pessimistic assumptions, what each one costs when it is wrong, with caches, OCC, and leases as examples.
*Alternative (paper, the classic):* Kung & Robinson, [*On Optimistic Methods for Concurrency Control*](https://www.eecs.harvard.edu/~htk/publication/1981-tods-kung-robinson.pdf), ACM TODS 6(2), 1981.

### Lecture 9 (week 9): Testing Data Systems: Concurrency and Parallelism

Arc: how anyone can trust a database whose bugs depend on timing. The techniques of SQLite, the gold standard, are shown one at a time on our own code. A multimedia research system shows the same bugs in practice, with a live demo. Flaky tests show why a test suite loses its value when its tests fail at random, and how to keep the engine's concurrency tests deterministic. 44 slides, including the title and 5 agenda slides; the agenda returns as the transition before each segment.

**Segment 1: Lecture 8 recap in one slide (1 slide)**

* Two writers, one table: without concurrency control the last commit silently overwrites the first (lost update); optimistic (our engine, `putIfAbsent(base + 1)`) vs. pessimistic (a lock per table) coordination, with the real systems on each side; strict vs. relaxed conflict rules; the race tested without threads by a lambda in the `beforeCommit` hook. Left open: the bugs that only two real threads can find.

**Segment 2: Testing concurrent code, the first mandatory reading (12 slides)**

* Concurrency (several tasks in progress, possibly taking turns on one core) vs. parallelism (work running at the same instant on different cores), with a show-of-hands quiz on four cases.
* What goes wrong when threads share data: lost update, check-then-act, torn read, and deadlock, one example each. One counter, six possible orders, only two of them correct; a race is a bug whose result depends on which thread gets there first, and 10 steps per thread already give 184,756 orders.
* The reading, *How SQLite Is Tested*: 590 times as much test code as library code (92 million lines for 155.8 thousand), and four independent harnesses: the TCL tests, TH3, SQL Logic Test, and dbsqlfuzz. The techniques behind them follow one per slide, each on our own code and each tied back to SQLite.
* Stress testing: two threads add to the counter in many rounds started by a `CyclicBarrier`, with a rule as the oracle; it fails in about 1 of 50 runs, so a pass proves little.
* Test oracles: one at a time (the serial orders of Lecture 8), a rule that holds in any order, another program (our engine vs. DuckDB, rows compared sorted), and another way of doing the work (1 thread vs. 8 threads).
* Forcing the bad order with a hook: an empty call between read and write that the test fills in, so the counter fails every run on one thread; the cases a hook cannot reach (waiting for a lock, visibility, races inside one line or a library call) need real threads.
* Mutex assertions: an `assert lock.isHeldByCurrentThread()` in the code itself fails a single-threaded test whenever a method skips the lock.
* Crash testing: a test that restarts the engine without `close()` shows that a committed `COPY` is lost; once each commit goes to disk, crash at every step.
* Testing the tests: coverage shows which lines run, mutation testing plants a bug (`put` instead of `putIfAbsent`) and checks that the tests fail.
* Regression tests: a test that shows a bug stays after the fix; the Lecture 8 hook test stays, while the counter's atomic fix leaves no gap for a hook, so only a stress test remains.

**Segment 3: Testing a multimedia research system, with a live demo (11 slides)**

* Exquisitor, a multimedia retrieval system: preprocessing, a database, an index (FAISS and ecpfs, an eCP implementation), an API, and a user interface; discussion of where things happen at the same time; just enough pytest to read the tests.
* A shared index setting: one user's widened search scope stayed on the shared index for every user; the fix passes the scope per search, with a single-threaded test.
* Splitting one search over several threads, with a single-threaded search over every embedding as the oracle, run for 1, 2, and 8 cores; unusual core counts and batch sizes found three bugs, and the known one is written down as a `pytest.mark.xfail(strict=True)` test.
* A model loader with two bugs: a request sees a half-loaded model (a torn read, `KeyError`), and two requests load the same model (check-then-act). The fix is double-checked locking with the encoder stored last, replayed by hand, then tested with two real threads, a fake load that pauses, and a timeout on every wait.
* Components bring their own threads: PyTorch and FAISS each bring a copy of OpenMP and crash in one program; a deadlock between a search, a disk read, and inserts on rayon's global pool, found by a thread dump. Rule: work on a shared pool must never wait for that same pool.

**Segment 4: Flaky tests, the second mandatory reading (13 slides)**

* Fowler's essay: a flaky test passes and fails without a relevant code change; non-deterministic tests are "a virulent infection" of the whole suite, because once one red test is ignored, real failures are ignored too. The essay's five causes, plus two more for databases: result order and randomness.
* How common they are: Luo et al. (FSE 2014, 201 fixing commits in 51 Apache projects), Google (2016, about 1.5% of test runs flaky), root causes at SAP HANA (2026, concurrency the most common at 23%), and LLM-generated tests for SAP HANA, DuckDB, MySQL, and SQLite, which are slightly flakier than existing tests, mainly because of a missing `ORDER BY`.
* Quarantine, then fix: the healthy suite stays trusted; quarantine is not retry.
* Seven causes, one slide each with its fix: shared state (`@TempDir`, no static mutable state), asynchronous behavior (a callback or polling with a wait limit), remote services (a test double), time (an injected `java.time.Clock`), resource leaks (try-with-resources, port 0), result order (`ORDER BY` or set semantics), and unseeded randomness (a logged seed).
* Why not sleep: a sleep on the Lecture 8 race encodes a hope, not a schedule; latches replace it (Segment 3).
* Rule of thumb: what does the test share with other tests, what does it call outside the test, and what does it assume about order, timing, and chance?
* Prevention by design: deterministic simulation in FoundationDB and TigerBeetle; the `beforeCommit` hook is the smallest version of the same idea.

**Segment 5: Summary and outlook (1 slide)**

* Testing concurrent code (stress tests find races by chance, hooks force a known bad order, oracles define the right result), the multimedia system's bugs and fixes, and the seven causes of flaky tests. Next week: Joins and Multi-Way Plans.

Dropped from the earlier plan for this lecture: SQLite's anomaly testing, fuzzing, and MC/DC coverage; metamorphic testing beyond the oracles of slide 11, SQLancer, and property-based testing with jqwik (speaker notes only); the no-thread snapshot test; the parallelism segment (exchange operators, morsel-driven parallelism, hash joins and aggregation on many cores, Amdahl's law); race detectors and jcstress.

**Exercise** (detailed handout: *Exercise 9*): ship Part 2, a write-up week, not a feature week: freeze and green; one demonstrated conflict as the report's evidence, pulled from the engine's own log; the report on versioning, conflict detection, and reflections, including whether versioning should have been designed in from week 1; optional demo. **Part 2 hand-in Nov 12.**

**Reading (white paper):** [*How SQLite Is Tested*](https://www.sqlite.org/testing.html) (sqlite.org).
**Reading (essay):** Martin Fowler, [*Eradicating Non-Determinism in Tests*](https://www.martinfowler.com/articles/nonDeterminism.html), 2011.
*Alternative (paper):* Luo, Hariri, Eloussi & Marinov, [*An Empirical Analysis of Flaky Tests*](https://dl.acm.org/doi/10.1145/2635868.2635920), FSE 2014. *Alternative (paper):* Rigger & Su, [*Testing Database Engines via Pivoted Query Synthesis*](https://www.usenix.org/conference/osdi20/presentation/rigger) (SQLancer), OSDI 2020.

### Lecture 10 (week 10): Joins: Algorithms and Multi-Way Plans

Arc: Part 3 opens. The running example and the grammar come first, and the binder learns to resolve names across tables. The join algorithms of Intro DB are repeated, then become operators inside the engine; the hash join is the one the engine builds, and four tables become a left-deep plan in `FROM`-list order, with filters pushed below the joins. That plan is deliberately naive: Lecture 11 makes it informed, and Lecture 12 measures the difference. The reading asks what happens when the build side no longer fits in memory. Equality joins only, in the course and in every example. 47 slides, including the title and 8 agenda slides; the agenda returns as the transition before each segment.

**Segment 1: Lecture 9 recap (1 slide)**

* Multimedia system testing, flaky tests (quarantine, then fix; seven causes), testing concurrent code (stress tests, hooks, oracles); Part 2 concluded.

**Segment 2: Part 3 introduction (7 slides)**

* Part 3 at a glance: week 10 joins in `FROM`-list order, week 11 orders by statistics, week 12 measures best vs. worst order; the insight that a plan is a tree the planner can rearrange using metadata. Report hand-in Dec 3; all three reports bundled into Wiseflow on Jan 11, 2027.
* The running example: four small tables, `orders`, `customers`, `products`, `cities`, joined on names (`o_custname = c_name`, `o_prodname = p_name`, `c_city = ct_city`); Anna's two orders are the repeated key that makes the hash join interesting.
* The required command shape: implicit-join syntax, a table list in `FROM` and `AND`-connected join predicates in `WHERE`; at least four tables must work; the planner turns column-to-column predicates into joins instead of a cross product; runs unchanged in DuckDB.
* The grammar grows: `predicate : filter | join`, so filters (column vs. constant) and joins (column vs. column) land in separate AST lists; `SelectStatement` gets `tableNames`, `filters`, `joins`.
* Two simplifications: the join order is the `FROM`-list order, with the first table building the hash table, the baseline Exercise 11 beats and Exercise 12 measures; column names stay unqualified, each living in exactly one listed table, as TPC-H's per-table prefixes make natural.
* How the binder works: every name is looked up in all tables of the `FROM` list, and exactly one must own it; the joined row is the table schemas concatenated in `FROM`-list order, so a name also gets its position; one resolution helper for binder and planner, written once, unit-tested, used twice.
* Binder errors, each next to DuckDB's behavior: unknown and ambiguous names (DuckDB agrees); a join across two types and a join within one table (DuckDB runs both; we reject more, because Java `equals` never matches a `LONG` and a `DOUBLE`).

**Segment 3: From join methods to join operators (11 slides)**

* Repeat of Intro DB Lecture 9, copied: nested loop, hash, and sort-merge join on Intro DB's purchases and products, each with its idea, its complexity, and its Java method; the benchmark over 10 million purchases (33 s, 0.5 s, 5.3 s).
* What changes inside an engine: two child operators instead of two lists, one row per `next()`, loop state in fields between calls, `open`/`next`/`close`, and a summary log line in `close()`.
* Nested loop join as an operator: the current left row in a field, the right side rescanned per left row; 12 comparisons against the hash join's 4 inserts and 3 lookups.
* Hash join as an operator: the build loop moves into `open()`, the probe loop into `next()`, the inner loop over matches becomes a cursor; blocking on the build side, streaming on the probe side.
* Sort-merge's niche (sorted inputs, sorted output, short memory), the traded lead on modern hardware, and the choice: our engine implements hash only.

**Segment 4: The hash join operator (7 slides)**

* Build, then probe, on `orders` ⋈ `customers`: build drains one child into a hash table from key to rows, probe streams the other; one side must fit in memory, the other only streams.
* Quiz: which side goes into the hash table, how the operator knows, and what a filter on `orders` (`o_quantity = 2`) changes. Answers in the notes: ideally the smaller side, today the order of tables in the SQL text; the planner tells it through the constructor arguments; the filter leaves 1 order, but estimates are next week.
* `open()`: `Map<Object, List<Object[]>>`, because keys repeat; a map to single rows would silently drop one of Anna's orders.
* `next()`: a cursor (`matches`, `nextMatch`) emits one match per call; probe rows without a partner are skipped, an inner join.
* The cursor call by call, with the real `close()` log line: `rowsBuild=4 keys=3 rowsProbe=3 rowsOut=4`.
* Output size smaller, equal, or larger than the input: the sum over keys of build rows × probe rows; a filtered foreign-key join (3), a foreign-key join (4), a self-join on `c_city` (5).
* Quiz: how to make the output explode to N·M rows (`orders` and `shipments` joined on a customer name every row shares), and what that means for the next join's build side.

**Segment 5: Multi-way plans (6 slides)**

* Four tables, three joins: the join graph, one node per table and one edge per predicate; a chain here, often a star.
* Tree shapes: left-deep, right-deep, balanced; same rows, different intermediate results. The notes count the plans: 120 binary trees for four tables, 40 without cross products, 8 of them left-deep.
* Our engine: left-deep in `FROM`-list order; the first table builds the first join, every next table probes, the intermediate result builds; each new table needs a predicate to a table before it.
* The plan with row counts: 4 rows at every stage; each join's `rowsOut` is the next join's `rowsBuild`, the number Exercise 11 optimizes and Exercise 12 measures; the three log lines in the notes.
* Optional: self-joins and aliases, the extension that removes the no-clashing-names rule; DuckDB's 5 rows.
* Predicates not needed to be supported: a table no predicate connects to the tables before it (rejected, with a hint to reorder the `FROM` list), and a second predicate between two tables (rejected or applied as a filter, as the design document says).

**Segment 6: Filter pushdown (1 slide)**

* The same three-table query with the filter above and below the joins: same result, every join sees fewer rows, and the filter right above its table's scan keeps min/max pruning working. The notes estimate the row counts bottom-up (scan, filter by 1/NDV, join by the larger NDV) and name where estimates go wrong: skew, correlation, compounding; Lecture 11 builds on this.

**Segment 7: Running out of memory, the optional reading (3 slides)**

* Shapiro's question, four algorithms (sort-merge, simple hash, GRACE hash, hybrid hash), the square-root memory requirement, and the result that hybrid hash dominates.
* The four algorithms on one map, idea and "good when"; today's `HashJoinOperator` is the case where the whole build side fits.
* Partitioned hash join (GRACE) in one diagram: both inputs partitioned by the same hash, then each pair joined; memory holds one build partition; every row written and read once. Hybrid hash keeps partition 0 in memory.

**Segment 8: Summary and outlook (2 slides)**

* Exercise 10 in one slide: grammar, binder, resolution helper, `HashJoinOperator` with its cursor and log line, the left-deep planner with filters pushed down and cross products rejected, the testbed against DuckDB, tag `v0.10`.
* Summary: binding, join operators, the hash join, plans, pushdown, running out of memory. Next week: The Optimizer: Cardinality Estimation, Join Ordering.

Dropped from the earlier plan for this lecture: inequality joins and the DuckDB `EXPLAIN` slide; the separate slide with the pushdown rule and its implementation; the slide on why the engine does not spill, with the week 12 benchmark's 10-million-row hash table and its `OutOfMemoryError` (left to Lectures 11 and 12); the DuckDB footnote on all-`STRING` CSVs.

**Exercise** (detailed handout: *Exercise 10*): multi-table hash joins, executed in `FROM`-list order, deliberately naive, the baseline week 11 beats. The grammar grows table lists and `AND`; the binder resolves unqualified names across tables, with ambiguity and type-mismatched join keys as errors; a Volcano hash-join operator (build, probe, a cursor for duplicate keys) folds left-deep chains over at least four tables; filters stay pushed below the joins, so per-table pruning keeps working; every join logs `rowsBuild`/`rowsProbe`/`rowsOut` in `close()`, so intermediate sizes enter the log the week they exist. Optional extensions: qualified names and aliases, column lists.

**Reading (paper):** Shapiro, [*Join Processing in Database Systems with Large Main Memories*](https://dl.acm.org/doi/10.1145/6314.6315), ACM TODS 11(3), 1986.
*Alternative (paper):* Schuh, Chen & Dittrich, *An Experimental Comparison of Thirteen Relational Equi-Joins in Main Memory*, SIGMOD 2016.

### Lecture 11 (week 11): The Optimizer: Cardinality Estimation, Join Ordering

Arc: the `FROM` list stops being the plan. NDV joins the catalog, three formulas turn catalog numbers into row estimates, and a search picks the join order with the smallest intermediate results. Every formula is tried on Lecture 10's four tables, extended by three orders, one customer, and one city, so each estimate can be checked by hand; the lecture's query adds two range filters (`ct_population > 1000000 AND p_price > 1000.0`) so that different joins get different estimates. Full search, greedy, dynamic programming, and randomized search each run on the same four tables. The log then shows where the estimates were right, where they were wrong, and why: skew, the NDV merge, and correlation. Aggregation closes the lecture as the optional extension of Part 3. 47 slides, including the title (with a photo) and 8 agenda slides; the agenda returns as the transition before each segment.

**Segment 1: Lecture 10 recap (1 slide)**

* Hash join (build a map from key to rows in `open()`, a cursor for repeated keys in `next()`) and plans (left-deep in `FROM`-list order, intermediate result counts are critical for estimating performance); the plan was deliberately simple, today it gets optimized.

**Segment 2: Plans are choices (2 slides)**

* Join order motivation, a sneak peek into Exercise 12: the same three-table query over 100,000 `orders` and `shipments` at 2,370 ms in one order (a 10-million-row intermediate result) and 692 ms in another; same tables, same predicates, same result.
* The running example: Lecture 10's tables with orders 104 to 106, customer Dan, and city Odense, 16 rows in all, and the four-table query with two filters; result: the 4 bike orders of customers in big cities.

**Segment 3: Statistics in the catalog (2 slides)**

* What the catalog knows after Parts 1 and 2: rows and min/max per partition, merged exactly across the partitions a statement reads; two questions it cannot help estimate, the rows of an equality filter and of a join.
* NDV, the number of distinct values: collected during `COPY`, per partition, in the same pass as min/max, exact within a partition with a `HashSet`, and logged per column and partition. Unlike min/max, NDVs do not add up; the merge rule (max as a lower bound, sum as an upper bound) and missing NDVs for tables copied before `v0.11` are design decisions, in the notes.

**Segment 4: Cardinality estimation (14 slides)**

* Filters: a scan is the only exact number; equality |R| / ndv(col) under uniformity; range |R| / 3 (Selinger's 1979 magic constant, still PostgreSQL's default) or interpolation from min/max; selectivity defined.
* Example `o_quantity = 2` on `orders`: estimated 2, actual 1, because the data is skewed.
* Equality joins: |R ⋈ S| ≈ |R| · |S| / max(ndv(R.a), ndv(S.b)), derived from rows per key and the containment assumption, with a step-by-step proof on a side-note slide.
* Example on the three pairs of joins: foreign-key joins to a unique key are estimated exactly; Lecture 10's explosion is the same formula with ndv = 1.
* Example filter and join (Lecture 10's quiz, answered): the filter's error flows into the join, and the filtered `orders` now builds the hash table.
* The estimator as pure functions over catalog numbers, in Java: no data touched, unit-testable on statistics written by hand, never 0 for a nonempty input.
* Chained joins compound: an intermediate result has no statistics, its NDVs come from the base tables, errors multiply.
* Example: two plans of the four-table query, 11 against 3 estimated intermediate rows (11 against 7 actual); both estimate the result at 1 row, it has 4.
* Worked example from the benchmark on two slides: max-merged NDVs of 662 and 665 where the truth is 1,000; greedy still picks the min order from either `FROM` list (711 and 719 ms); the first estimate is 1.50 times too large and the second 2.26 times, the square.
* The independence assumption, and the example "Copenhageners ride bikes": both cities get the same estimate, the truth is 4 and 0; even exact per-column selectivities do not help, only statistics over column pairs across tables would.
* The reading: Leis et al.'s findings on real data (errors of orders of magnitude, growing with joins, underestimates dominate, estimates matter more than search), with two Jaffray posts as mandatory reading and Leis et al. as optional.

**Segment 5: Join ordering (10 slides)**

* The search space: left-deep orders, all binary trees, and left-deep plans without cross products on a chain (8 for four tables); the course's restriction; when a cross product pays off (filtered dimensions of a star), and why optimizers still exclude them.
* Four search strategies on the same query: full search, greedy, dynamic programming, randomized search.
* Full search over all 8 plans with estimated and actual cost (the sum of intermediate results): the filtered tables first win both ways; the estimates swap the ranks of two other pairs of plans.
* Family 1, greedy: smallest-relation-first and Greedy Operator Ordering (Fegaras 1998); the course heuristic, restricted to left-deep plans, with the build side chosen by size. Example on two slides with the engine's `JoinOrder` log lines: greedy finds the best plan with 5 estimates; a counterexample in the notes.
* Family 2, dynamic programming: Selinger's System R (1979), about n · 2ⁿ steps; DPccp and DPhyp, the algorithm inside DuckDB. Example table over the connected sets, computed by hand: the same best plan.
* Family 3, randomized search: iterative improvement with a local minimum and a restart, simulated annealing, QuickPick, PostgreSQL's genetic search beyond `geqo_threshold`.
* The three families compared: what each explores, its cost, whether it guarantees the best plan for the estimates, and where it is used; all three are misled by the same wrong estimate. The course uses greedy.

**Segment 6: Exercise: -j argument (4 slides)**

* Forcing an order: `-j optimized` is the default, `-j syntax` makes the `FROM` list the plan as in week 10; no hint syntax, so every script still runs in DuckDB, and week 12's benchmark forces its orders this way.
* `-j optimized` chooses the build side: the smaller estimated input builds, which turns the left-deep plan into a zig-zag tree with smaller hash tables.
* Same results: both modes must return the same multiset of rows, compared sorted; the row order may differ, and a final projection restores the `FROM`-list column order.
* `estRows` next to `rowsOut` in every join's log line; the engine ingests its own log to find its worst estimate, as Part 3's report asks.

**Segment 7: Aggregation, the optional extension (4 slides)**

* `GROUP BY` with `min`, `max`, `count`, `sum`, in DuckDB syntax, on the testbed: the one operator family the baseline engine lacks.
* Hash aggregation: one accumulator per group, blocking like the join's build side; the accumulator contract init, update, finish, per function.
* A plan with aggregation on top of two hash joins, next to DuckDB's `HASH_GROUP_BY` plan.
* `max()` in Java: an `Accumulator` interface, a `MaxAccumulator`, and the `computeIfAbsent` loop in `open()`.

**Segment 8: Summary and outlook (1 slide)**

* Statistics, estimation, join order, build side, aggregation. Next week: What We Skipped, Where Engines Go.

Dropped from the earlier plan for this lecture: the pipeline diagram from metadata to plan; the separate `OutOfMemoryError` slide (left to Lecture 12); sketches (HyperLogLog, moved to Lecture 12); the summary of estimates against actuals; the outlook on re-optimization; the Exercise 11 slide.

**Exercise** (detailed handout: *Exercise 11*): the join optimizer. `docs/optimizer-design.md` first: which statistics, how per-partition NDVs merge (max is a lower bound, sum an upper bound; sketches merge exactly), and what a missing statistic means for pre-release tables, with sources cited and own research encouraged. Then NDV collection in `COPY`, each value logged as created; the estimator as pure functions over catalog numbers; greedy smallest-intermediate ordering with the smaller estimated input building; a `-j syntax` flag that reproduces week 10's `FROM`-order plan, which is how week 12 forces orders; one log line per executed join carrying `estRows` and `rowsOut`; and the metamorphic test that a rearranged plan returns identical rows. (Optional) `GROUP BY` operator.

**Reading (blog posts):** Jaffray, [*Lightweight Cardinality Estimation with Density*](https://buttondown.com/jaffray/archive/lightweight-cardinality-estimation-with-density), NULL BITMAP, 2025; Jaffray, [*Independence and the Futility of Cardinality Estimation*](https://buttondown.com/jaffray/archive/independence-and-the-futility-of-cardinality), NULL BITMAP, 2023.
*Optional (paper):* Leis et al., [*How Good Are Query Optimizers, Really?*](https://www.vldb.org/pvldb/vol9/p204-leis.pdf), PVLDB 9(3), 2015 (with the 2025 follow-up, [*Still Asking: How Good Are Query Optimizers, Really?*](https://www.vldb.org/pvldb/vol18/p5531-viktor.pdf)).
*Reference for the math:* PostgreSQL 18 documentation, [*69.1. Row Estimation Examples*](https://www.postgresql.org/docs/18/row-estimation-examples.html).
*Alternative (paper, the classic):* Selinger et al., [*Access Path Selection in a Relational Database Management System*](https://people.eecs.berkeley.edu/~brewer/cs262/3-selinger79.pdf), SIGMOD 1979.

### Lecture 12 (week 12): What We Skipped, Where Engines Go

Arc: the closing lecture. A recap and the exam first, then the honest list of what the engine lacks (parallelism, distribution, security, AI operators), the lecturer's own research on column statistics and partition pruning, where AI-written code now beats hand-written code, and the trend that reframes the whole course: engines built for one workload, increasingly by AI. 40 slides, including the title and 6 agenda slides; the agenda returns as the transition before each segment.

**Segment 1: Lecture 11 recap (1 slide)**

* The estimation formulas with their assumptions, the four join-order searches with cost as the sum of the intermediate results, the smaller estimated input as build side, and the two error sources: compounding over chained joins and correlation.

**Segment 2: Course summary and exam (2 slides)**

* The course on one slide: twelve topics, one per lecture; these are the exam topics, and each student draws two.
* The exam: 60% project reports, 40% a 20-minute individual oral exam: two drawn topics (about 7 minutes each), questions on the team's engine, reports, and repository (about 3 minutes), and the grade (about 3 minutes).

**Segment 3: What we skipped, where engines go (9 slides)**

* What the engine lacks: it trusts one machine, one thread per query, and one user, and answers only what SQL can express; a table of five gaps (parallelism, distributed compute, distributed storage, security, AI operators), each with what our engine does and what production engines do. The notes name durability, recovery, and indexes as further gaps, without slides.
* Parallelism within one machine: Volcano's exchange operators with a fixed degree of parallelism against morsel-driven execution (DuckDB, Umbra); our partitions are natural morsels; the hash join builds and probes in parallel; skew and operators that must see all rows make it hard.
* Distributed compute: broadcast join against shuffle join, chosen from Lecture 11's estimates; the network is the new disk; co-partitioned tables move no data.
* Distributed storage on two slides: object storage with stateless compute nodes and local caches, a shape the course's immutable partitions and catalog already fit (Snowflake, Iceberg, Delta Lake); replication, and consensus (Paxos, Raft) to agree on the catalog version, where first-committer-wins becomes a compare-and-swap on a replicated pointer.
* Security on three slides: the threat model (injection, users reading what they should not, snooping on the wire, theft of the disk, abuse of legitimate privileges), one defense each; SQL injection and prepared statements, role-based access control and row- and column-level policies, with the binder as the place for privilege checks; encryption at rest (per-file keys fit immutable partitions), key management as the hard part, encryption in transit, and auditing, for which the CSV log with session and statement ids is half an audit log already.
* AI operators: AI filters and AI joins on natural-language conditions; |R| or |R| · |S| LLM calls, the optimizations (exact filters first, batching, caching, cheap models first), a selectivity unknown until rows are sampled, and DuckDB no longer usable as the oracle.

**Segment 4: Current research: column statistics and partition pruning (15 slides)**

* The workshop paper, Lecture 2's mandatory reading: the pruning efficiency of different statistics under varying workloads, data distributions, and cardinalities; a micro benchmark based on real-world use cases; larger metadata (10–100x) can pay off; a first set of guidelines for selecting statistics on insert.
* Pruning at compile time: the optimizer skips row groups whose min/max cannot match the predicate.
* The micro benchmark: use cases (sensors sending outdated data, default values standing in for nulls after migrations, outliers); 1 billion rows (20 GB) in 122,071 partitions of 8,192 rows; sorted, unsorted, and outlier measurement times; 100 to 100,000 distinct sensor IDs; point and range queries.
* The statistics analyzed on top of the min/max baseline (min/max clusters, dictionaries, Bloom filters), and four result slides: min/max is already optimal on sorted data, min/max clusters encode the gaps outliers leave, large Bloom filters win on unsorted data, and the end-to-end runtime.
* Can AI do better? A small database problem for AI to implement: 1M IP addresses in 10K partitions, one summary of at most 32 bytes per partition, 1,000 queries, scored by the percentage of pruned partitions; the four-method Java interface to implement.
* Results, human code against agent code: hand-written min/max 1.43% and Bloom filter 67.61%; OpenEvolve 1.43% and Codex 68.31% (March 2026); Claude Opus 5.5 82.91% (October 2026), close to the theoretical ceiling of about 83%; a slide with the newest results (November 2026).

**Segment 5: Bespoke OLAP, the mandatory reading (5 slides)**

* The price of generality (Wehrstein et al., TU Darmstadt): general engines pay for runtime schema interpretation, generic data representations, and abstraction layers on every query; manual specialization does not scale; an LLM agent synthesizes the engine instead: one size fits one.
* The DBMS contract (schema, query templates, parameter ranges, data) and the agent loop: plan the storage layout, build a base engine checked against DuckDB, optimize in four stages, add multi-threading; no cost model, join orders are benchmarked on sampled parameters.
* The course, run by a machine: DuckDB as the oracle, small test data, benchmarking, Git, and hotpatching keep the agent honest, because LLM agents "are systematically unreliable at recognizing when a change has made things worse".
* Results: single-threaded, 11.17× faster than DuckDB on TPC-H SF20 and 45.33× on CEB SF2; $276–303 API cost and 10–30 h synthesis time per engine; faster than DuckDB on every query and than Umbra on all but two; about 11,600 lines of C++; the ablation shows that storage and optimization both matter.
* Where data systems go: from a few general-purpose databases, to many data products, to AI-built data products for single workloads.

**Segment 6: Thank you (1 slide)**

* The bundled reports go to Wiseflow by January 11; the oral exam is on January 26 and 27, with the schedule sent by email and via LearnIT.

**Exercise** (detailed handout: *Exercise 12*): ship Part 3, a write-up week: freeze and green; the join-order benchmark: one 3-way join forced into its best and its worst order plus the optimizer's own pick, ≥5 runs each, measured from the engine's own log and analyzed with the engine's own joins; the report (optimizer design and statistics, benchmark setup and results, reflections: the work and the code delta since Part 2 via `git diff --stat`, and how far the team now trusts its largely AI-written engine); tag v1.0; optional demo; course retrospective. **Part 3 hand-in Dec 3.**

**Reading (paper):** Wehrstein, Eckmann, Jasny & Binnig, [*Bespoke OLAP: Synthesizing Workload-Specific One-size-fits-one Database Engines*](https://arxiv.org/abs/2603.02001), arXiv 2603.02001, accepted to VLDB 2026.
*Alternative (papers):* Pedreira et al., *Velox: Meta's Unified Execution Engine*, PVLDB 15(12), 2022; Raasveldt & Mühleisen, *DuckDB: an Embeddable Analytical Database*, SIGMOD 2019.

---

## Coverage check: required topics → lectures

| Required topic | Covered in |
|---|---|
| Build tools: unit/E2E testing, CI/CD, rolling releases | **L1** (+ practiced in every PR all semester), **L5** (rolling releases, schema changes in the catalog) |
| Testing approaches, building for testability | **L1** (unit vs. integration defined), **L2** (practiced, package-private mechanics), **L5** (testing with production queries), **L9** (deep dive: SQLite, a research system, flaky tests, deterministic concurrency tests) |
| Benchmarking: design, methodology, honest reporting | **L6** (micro vs. macro benchmarks, real vs. synthetic workloads, the eight pitfalls, rules for figures, tables, and text; practiced in all three reports) |
| Logging, log formats, ingestion (rotation, ingestion semantics) | **L1** (SLF4J and Log4j2, the CSV log schema, reading logs with grep and with the engine), **L5** (dogfooding, log analysis use cases, debugging with the log, canonical log lines) |
| Data storage formats (Parquet, CSV, binary) | **L2**, **L7** (storage-model repeat; PAX in DuckDB, Snowflake, and Parquet) |
| Parsers and parsing SQL | **L3** (+ grammar growth in L10) |
| Query optimization: statistics, join ordering, pruning | **L11** (NDVs, min/max summaries per Intro DB L9) |
| Execution techniques (pull vs. push, Volcano) | **L4** |
| Scalability: memory pressure, data partitioning, parallelism | **L4** (parallelism: exchange operators vs. morsels), **L10** (memory pressure: spilling sorts and partitioned hash joins), **L12** (parallelism within one machine, distributed compute and storage) |
| Extensibility (UDFs, libraries) and engine trends | **L12** (bespoke and composable engines) |
| *(Project-driven additions)* | L7–L8 light-weight transactions (copy-on-write in Snowflake, DuckDB, and PostgreSQL; update in place; versioned catalog; conflicts, optimistic vs. pessimistic concurrency control), L10 joins, aggregation in L11 |

---

## Notes and options

* **Optional extensions across the parts:** Part 1: column lists; Part 2: rebase instead of abort; Part 3: qualified names and aliases, column lists over joins, `GROUP BY` with `min`/`max`/`count`/`sum`.
* **Report assessment:** consider weighting architecture/measurements/reflections roughly equally, with PR + review history as supporting evidence of individual contribution; it also grounds the oral exam.
* **DuckDB as the oracle:** because all commands are copy/paste-compatible, every test script and report experiment can be cross-checked in DuckDB; worth stating in the project handout as the expected verification habit.
* **Guest-lecture options:** a practitioner on production incidents and observability; open table formats (Iceberg/Delta) as the industrial big sibling of the students' metadata design.
* **Reading load:** one primary reading per week, alternating papers and industry writing; alternatives listed where a stronger class can take the harder or the classic paper.
* **Unused Lecture 7 topics:** planned for Lecture 7 and not built: the engine's `DELETE` in detail, retention, dead bytes and compaction, and upgrading and downgrading persisted state. The draft outline was deleted because it no longer matched the deck; it remains in the git history. The upgrade and downgrade segment fits a later lecture on releases or the closing lecture.

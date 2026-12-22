# Project 1: Store, Copy, Select

How to Build Data Systems – Fall 2026

*This page is a summary. The real work, many more details, and the deliverables are defined in the weekly exercise sheets.*

**Objective.** Build a working single-user engine: create a table, load a CSV file into the engine's own binary storage format, and run filtered scans over it. Data lives in partitions with per-column min/max statistics, and the planner uses those statistics to skip partitions. From day one the engine logs its activity as CSV lines, the one format it can ingest itself, so the project ends with the engine analyzing its own log. Alongside the engine you set up the engineering discipline of the semester: pull requests with code review, CI, and tagged releases. All commands follow DuckDB syntax, so every script that runs on your engine runs unchanged in DuckDB.

```sql
CREATE TABLE trips (city STRING, distance LONG, price DOUBLE);
COPY trips FROM 'trips.csv';
SELECT * FROM trips WHERE distance > 100;
```

**The exercises.** One per week; no class on Sep 24.

| Week of | Exercise | You build |
|---|---|---|
| Aug 27 | 1: Team, Toolchain, and the First Green Pull Request | Repository, Maven build, CI, branch protection, CSV logging, v0.1 |
| Sep 3 | 2: Your Own Binary Format, Catalog, and Filtered Scans | Partitions, min/max statistics, catalog, predicate scans |
| Sep 10 | 3: Parsing SQL Text into a Bound AST | ANTLR grammar, AST records, binder, pretty-printer |
| Sep 17 | 4: A Volcano Pipeline and the SQL Front Door | Scan and Filter operators, planner-side pruning, the CLI |
| Oct 1 | 5: Reading the Log, Owning the Code, Designing the Experiment | Runnable JAR, log analysis with the engine, the experiment design |
| Oct 8 | 6: Experiment, Report, and Demo | The experiment, the chart, the report |

**Deliverables.** Hand-in on Oct 22, identical to Exercise 6's definition of done:

- [ ] Experiment run as designed: script and seed committed, at least 5 executions per point, median and spread reported, conditions stated.
- [ ] Chart created, with labeled axes and units.
- [ ] Report of 5–7 pages, submitted via LearnIT.
- [ ] Tag `v0.6` pushed, green in CI.
- [ ] Demo ready (optional).

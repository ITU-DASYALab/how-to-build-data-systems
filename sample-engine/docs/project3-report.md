# Project 3: The Join Optimizer, and What Join Order Is Worth

Team Sample Solution. How to Build Data Systems, Fall 2026.

Part 3 gave the engine multi-table hash joins, statistics in the catalog, and a planner that chooses
the join order from those statistics instead of from the `FROM` list. This report describes the
statistics and the estimator, plans one query by hand and checks the result against the engine's own
log, and then measures what the join order is worth. The measurements come from the engine's log,
and the log is analysed by the engine. The design record is `docs/optimizer-design.md` and the
experiment was designed in advance in `docs/join-experiment-design.md`.

## 1. Optimizer design

### 1.1 Which statistics, and where they live

The catalog has held two statistics per column per partition since week 2: the minimum and the
maximum. Part 3 adds a third, the number of distinct values, or NDV:

```java
record Summary(String min, String max, long ndv)
```

Row counts alone cannot rank joins. Any equi-join between the same two tables receives the same
estimate from `|R|` and `|S|`, so a planner with row counts only has nothing to choose between. The
min and max summaries answer a different question. They state whether a partition may contain a
matching value, not how many rows that value matches. NDV is the smallest statistic that makes the
equi-join formula of lecture 10 computable.

NDV is collected during `COPY`, in the same pass that computes the minimum and the maximum, using
one `HashSet` per column per partition. The count is therefore exact. At course scale a partition
holds at most 1024 rows and the set is discarded as soon as the summary is written, so the cost is
one pass over data that is already in memory. At a billion rows the set is the wrong structure,
because its size is the quantity it measures. A distinct-value sketch such as HyperLogLog would
bound the memory to a few kilobytes per column. Section 1.2 gives a second and stronger reason to
prefer a sketch.

The statistics stay in the catalog and not in the data files. The planner reads them before it opens
any data file, so a statistic that lives inside the file it is deciding about would defeat its own
purpose. The catalog stores no table-level NDV. A table is a partition list that changes on every
commit, so a stored table-level number would require maintenance on every `COPY` and every `DELETE`.
The planner instead derives it per statement, from the partitions that survive pruning. That is also
the correct scope: a query whose filter prunes half the partitions should not be estimated using
statistics from the half it never reads.

### 1.2 Merging per-partition NDVs

Minimum and maximum merge exactly, because the minimum of the minima is the minimum. NDV does not.
The same value may appear in any number of partitions. All that is known about a table's NDV is that
it lies between the largest per-partition count, if every partition holds the same set of values,
and the sum of the counts, if the partitions hold disjoint sets.

We take the lower bound:

```java
long mergeNdv(long left, long right) { return Math.max(left, right); }
```

merged over the partitions the statement reads, then clamped to their row count.

We chose the maximum over the sum for two reasons. First, the sum is unstable with respect to a
setting the engine controls. Halving the partition size counts a repeated value twice as often, so
the sum grows while the table does not. Join order would then depend on `maxRowsPerPartition`, which
is not a property we want to explain. The maximum moves toward the truth as partitions grow.
Second, the maximum is exact when one partition already contains every value of the column, which is
the case for a join key whose domain is smaller than a partition.

The maximum is weakest in the opposite case, and Section 2.4 measures exactly that case. The
direction of the error is predictable. NDV appears in the denominator of the join formula, so
underestimating NDV overestimates the join. Every estimate this optimizer produces is therefore too
large rather than too small, which is the safer direction for a heuristic whose purpose is to avoid
large intermediate results. It is a bias and not a guarantee, because the greedy rule compares
estimates against each other, so only an uneven error changes the chosen order.

A table copied before this release carries no NDV and reads back as `ndv=0`. Zero is not a possible
count, because a partition holds at least one row, so the absence of the statistic is
distinguishable from its value. `TableStats.ndv` substitutes the row count, which is the largest
value the column could have and amounts to assuming the column is unique. The remedy is to run the
`COPY` again.

### 1.3 The estimator

Three formulas, in `Estimator`, as functions of catalog numbers alone. None of them opens a file, so
all of them are unit-tested on statistics written by hand.

The **base table** estimate is the sum of the row counts of the partitions that survive pruning.
This is an equality rather than an approximation, and it is the only one in this report that is.

A **filter** with an equality keeps one value's worth of rows:

```
|σ(a = v) R| ≈ |R| / ndv(R.a)
```

which assumes that values are uniformly distributed. For `<` and `>` the engine uses a fixed
selectivity of 1/3, the constant Selinger et al. used in the 1979 System R paper for a comparison
the optimizer cannot evaluate at compile time. Interpolating from the min and max summaries would be
better and the summaries are already in the catalog. We did not do it because filters in this engine
prune whole partitions long before the estimate matters.

An **equi-join** on the predicate `R.a = S.b` produces

```
|R ⋈(R.a = S.b) S| ≈ |R| · |S| / max(ndv(R.a), ndv(S.b))
```

the formula of lecture 10. It expresses the containment assumption: the join key with the smaller
domain is contained in the larger, so every one of its values finds a partner, and the partner
appears as often as uniformity predicts. The larger of the two NDVs divides, because the smaller
domain is the one that is matched completely.

Two approximations follow the formula through a chain. For a join whose left input is an
intermediate result, the NDV of a column is taken to be the NDV of the base table that contributed
it. That assumes a join does not change the distribution of the columns it carries. Filters receive
the same treatment: the row count falls and the NDVs stay, so an equality filter on a join key is
invisible to the joins above it. Section 2.4 shows what these two assumptions cost.

### 1.4 The ordering heuristic

The planner is greedy, smallest estimated intermediate result first, over left-deep plans:

1. Estimate every table after pruning and after the filters pushed into it.
2. Start from the join with the smallest estimated output, over all join predicates.
3. Repeat: among the tables a predicate connects to the tables already joined, add the one whose
   estimated join output is smallest.
4. The input with the smaller estimated size builds the hash table; the larger one probes it.

Lecture 10 surveyed three families. This heuristic belongs to the first, greedy ordering, and is
Fegaras' Greedy Operator Ordering (DEXA 1998) with cardinality as the only cost. The second family
is exact enumeration, from Selinger's dynamic programming over left-deep plans to DPccp
(Moerkotte and Neumann, SIGMOD 2006). The third is randomized search for queries too large for
dynamic programming.

With at most four tables, exhaustive enumeration would also have been cheap: there are at most 24
left-deep orders. We chose greedy anyway, for the reason Leis et al. place at the centre of *How
Good Are Query Optimizers, Really?* (PVLDB 2015). What limits plan quality is estimate quality, not
search quality. A perfect search over the estimates of Section 1.3 would find the best of a set of
numbers that are themselves the approximation. Section 2.4 measures our estimates and finds them
wrong by a factor of 1.5 to 2.3, which is more than the difference between a greedy plan and an
optimal one at this size.

Step 4 is a separate decision with a direct cost. The build side is drained into a `HashMap` when
the operator opens, so it is the only input that must fit in memory. Section 2.3 shows that this
decision, not the order, is what separates our optimizer from week 10's plan on the good order.

A table that no predicate connects to the tables already joined is never chosen, at any step. The
greedy loop only examines predicates with exactly one endpoint outside the plan, so a cross product
cannot be chosen even when nothing else remains. The query is rejected instead.

### 1.5 Worked example: the benchmark query planned by hand

The benchmark query of Section 2 is

```sql
SELECT * FROM orders, shipments, customers
WHERE o_custkey = s_custkey AND s_custkey = c_custkey AND c_city = 'city042';
```

The statistics the planner reads, after pruning and after the filter:

| table | rows | NDV of the join key |
|---|---|---|
| `orders` | 100,000 | `o_custkey` = 662 |
| `shipments` | 100,000 | `s_custkey` = 665 |
| `customers` | 1,000 / 100 = 10 | `c_custkey` = 10 |

The 10 rows of `customers` come from the filter estimate, 1,000 / ndv(`c_city`) = 1,000 / 100, which
is exactly right. The NDV of `c_custkey` is then clamped to the 10 rows that remain.

The first step scores every pair:

```
orders ⋈ shipments     = 100,000 · 100,000 / max(662, 665) = 15,037,594
shipments ⋈ customers  = 100,000 · 10      / max(665, 10)  =      1,504
```

The second is smaller by four orders of magnitude, so the plan starts with it. `customers` has 10
estimated rows against 100,000, so `customers` builds the hash table. The plan then has one table
left:

```
(shipments ⋈ customers) ⋈ orders = 1,504 · 100,000 / max(665, 662) = 226,165
```

and `orders` at 100,000 rows is larger than the 1,504 estimated rows of the intermediate result, so
the intermediate builds. The chosen order is `shipments, customers, orders`.

The engine logs each combination it checks, and the three lines agree with the arithmetic above:

```
plan=orders    table=shipments join=o_custkey=s_custkey estRows=15037594
plan=shipments table=customers join=s_custkey=c_custkey estRows=1504
plan=shipments;customers table=orders join=o_custkey=s_custkey estRows=226165
```

## 2. Benchmark

### 2.1 Setup

A star schema was measured first and rejected. Its result is reported in Section 6 of
`docs/join-experiment-design.md` and is worth one sentence here, because it is a finding: with
1,000,000 orders and two dimensions, the min and the max order differed by 13%, with overlapping
spreads. The reason is structural. A dimension key is unique, so a join between the fact table and a
dimension can never produce more rows than the fact table. The largest possible intermediate result
is the fact table itself, the bad order costs at most two extra hash builds, and every order pays
the same fact-table scan, which dominates. No choice of scale removes this, because scaling the fact
table scales both terms.

The benchmark therefore uses two fact tables that share one foreign key. Both sides of the first
join then have duplicate keys, so the intermediate result is quadratic in the rows per customer
while the scan stays linear in them.

| table | rows | property |
|---|---|---|
| `customers` | 1,000 | 100 cities, round-robin, 10 customers per city |
| `orders` | 100,000 | exactly 100 per customer, shuffled key order |
| `shipments` | 100,000 | exactly 100 per customer, shuffled key order |

`bench/join_generate.py` writes the three files from the seed 20260807. The cities are assigned
round-robin and each customer receives the same number of fact rows, so the selectivity of the
filter is a stated number and not a measured one: `c_city = 'city042'` keeps exactly 10 of the 1,000
customers, which is 1%. The keys are shuffled afterwards, so that no partition holds a narrow range
of them. The query returns 10 · 100 · 100 = 100,000 rows in every configuration.

The two orders are the same statement with the `FROM` list permuted, forced with the flag of week 11:

- **max**, `FROM orders, shipments, customers` under `-j syntax`: the two fact tables join first,
  which pairs every order of a customer with every shipment of that customer, for all 1,000
  customers, and produces 10,000,000 rows.
- **min**, `FROM customers, shipments, orders` under `-j syntax`: the filtered dimension joins
  first, which leaves 1,000 rows.

Both `FROM` lists were also run under `-j optimized`, to test whether the planner has made the
order in which a query is written irrelevant.

Each configuration ran 5 times, each run a separate engine process and therefore a separate session.
The runtime is the `durationMs` of the executor's summary line, which excludes JVM startup and the
catalog read. The operating system's page cache is cold for the first run only, since all
configurations read the same three files. The JVM is cold in every run, because every run is a new
process, so no measurement here benefits from a warmed-up JIT. Conditions: WSL2 on Linux 6.18,
8 cores, 7 GB of RAM, OpenJDK 25.0.3, `ENGINE_JAVA_OPTS=-Xmx4g`, `maxRowsPerPartition` at the
default of 1024, engine at tag v1.0, machine otherwise idle.

### 2.2 Runtime

```
  end-to-end runtime, bar = median of 5 runs, milliseconds

  syntax-min      ##############                                      692  [662-758]
  syntax-max      ###############################################    2370  [2285-2525]
  optimized-min   ##############                                      711  [664-764]
  optimized-max   ##############                                      719  [683-740]
                  |---------|---------|---------|---------|---------|
                  0        500      1000      1500      2000      2500  ms
```

| configuration | runs | cold | median | min-max |
|---|---|---|---|---|
| `syntax-min` | 5 | 662 | 692 | 662-758 |
| `syntax-max` | 5 | 2525 | 2370 | 2285-2525 |
| `optimized-min` | 5 | 749 | 711 | 664-764 |
| `optimized-max` | 5 | 717 | 719 | 683-740 |

The max order is **3.4 times slower** than the min order. The spreads do not overlap and are not
close to overlapping: the slowest min run, 758 ms, is three times faster than the fastest max run,
2285 ms. Every configuration read the same 197 partitions and returned the same 100,000 rows.

### 2.3 Intermediate results, estimated and actual

| configuration | join | tables | estRows | rowsOut | est / actual |
|---|---|---|---|---|---|
| `syntax-min` | 1 | customers, shipments | 1,504 | 1,000 | 1.50x |
| `syntax-min` | 2 | customers, shipments, orders | 226,165 | 100,000 | 2.26x |
| `syntax-max` | 1 | orders, shipments | 15,037,594 | **10,000,000** | 1.50x |
| `syntax-max` | 2 | orders, shipments, customers | 226,129 | 100,000 | 2.26x |
| `optimized-min` | 1 | shipments, customers | 1,504 | 1,000 | 1.50x |
| `optimized-min` | 2 | shipments, customers, orders | 226,165 | 100,000 | 2.26x |
| `optimized-max` | 1 | shipments, customers | 1,504 | 1,000 | 1.50x |
| `optimized-max` | 2 | shipments, customers, orders | 226,165 | 100,000 | 2.26x |

The first join of the max order produces **10,000 times** more rows than the first join of the min
order, 10,000,000 against 1,000. Both orders then return the same 100,000 rows.

The runtime ratio, 3.4, is much smaller than the intermediate ratio, 10,000. The reason is that both
orders must scan both fact tables in full, since this engine has no index and passes no information
sideways from one join to another. That scan is a floor no join order can go below. Section 2.5
returns to this.

The two optimized configurations produce identical plans, identical estimates, and runtimes that lie
inside the spread of `syntax-min`. Their `joinOrder` field reads `shipments;customers;orders` for
both `FROM` lists, which is the min order with one difference: the optimizer also hashes the smaller
input. Under `-j syntax` the intermediate result always builds, which is week 10's rule, so
`syntax-min` builds a hash table of 10 customer rows and then one of 1,000 intermediate rows, while
`optimized` builds 10 and then 1,000 as well. On this query the two coincide. On the star-schema
pilot they did not, and the build-side choice alone made the optimizer faster than the best forced
order.

### 2.4 Where the estimates are wrong

Every estimate is too large, and by a factor that is the same in both orders: 1.50 for the first
join and 2.26 for the second. The cause is the merge rule of Section 1.2 and it can be computed
exactly.

Each fact table holds 100,000 rows over 1,000 customers in shuffled order, so a partition of 1024
rows contains about 640 distinct customer keys. The largest per-partition count is 662 for `orders`
and 665 for `shipments`, and the merge rule takes the maximum, so the planner uses 665 where the
true table NDV is 1,000. NDV divides in the join formula, so every first-level estimate is too
large by

```
1,000 / 665 = 1.504
```

which is the 1.50 in the table. The second join divides by the same underestimated NDV and also
multiplies by the already inflated estimate of the first, so its error is the square:

```
1.504² = 2.261
```

which is the 2.26 in the table. The measured ratios are 1.504 and 2.262. The error is not noise. It
is the merge rule, propagating.

**Did it matter?** No, and the reason is worth stating precisely. The error is a single factor that
multiplies every candidate estimate, because every join in this query uses the same underestimated
NDV. A common factor cancels when two candidates are compared, so the ranking is unchanged and the
planner chose the same order it would have chosen with perfect statistics. This is the point Section
1.2 predicted: a uniform bias is harmless and only an uneven error changes a plan. A query joining
one column with an accurate NDV and another with an underestimated one would not be so lucky, and
that is the case where a HyperLogLog sketch, which merges exactly, would earn its cost.

The filter estimate, by contrast, was exact. `customers` has 1,000 rows and 100 distinct cities, and
1,000 / 100 = 10 is the number of rows the filter actually kept. Uniformity held because the
generator made it hold.

### 2.5 Analysis through the engine

The benchmark labels each run with its configuration in `results/runs.csv`, and the engine then
joins that table with its own log:

```sql
CREATE TABLE logs (timestamp STRING, sessionId STRING, statementNumber LONG, threadId LONG,
                   logLevel STRING, className STRING, logMessage STRING);
CREATE TABLE runs (r_session STRING, r_config STRING, r_repetition LONG);
COPY logs FROM 'results/joinbench.log';
COPY runs FROM 'results/runs.csv';
SELECT * FROM logs, runs WHERE sessionId = r_session AND className = 'HashJoinOperator';
```

The join returns 80 rows, one per executed join operator across the 20 runs, each labelled with the
configuration that produced it. Every number in Sections 2.2 and 2.3 comes from those rows. This is
the third time the engine has analysed itself, after week 5's error census and week 6's sweep, and
the first time the analysis needs a join to be possible at all. The engine has no aggregation, so
the median and the grouping are computed in Python from the rows the engine returns. The labelling,
which is the part that requires a join, is the engine's own work.

### 2.6 Verdicts

The four hypotheses of `docs/join-experiment-design.md` were stated before the measured runs.

**H1, the intermediate results differ by four orders of magnitude: confirmed.** 10,000,000 against
1,000, both exactly as computed in advance.

**H2, the max order is at least three times slower: confirmed.** The ratio of the medians is 3.4 and
the spreads do not overlap.

**H3, the optimizer picks the min order whatever the `FROM` list says: confirmed.** Both optimized
configurations log `joinOrder=shipments;customers;orders` and their medians, 711 ms and 719 ms, lie
within the 662 to 758 ms spread of `syntax-min`. Writing the query badly costs nothing once the
optimizer is on.

**H4, the estimates are too large by the same factor in both orders: confirmed, with a correction.**
Both estimates exceed their actual sizes, and the factor is identical in the two orders at each
level, 1.50 and 1.50 for the first join and 2.26 and 2.26 for the second. The hypothesis predicted
one factor. The measurement shows the factor compounds with the depth of the join chain, as the
square at the second level.

A fifth result was not hypothesized and is worth recording. The same query returns exactly the same
100,000 rows under both plans, checked by sorting the output of `syntax-min` against `optimized-min`
and of `syntax-max` against `optimized-max`. The comparison is within a `FROM` list and not across
them, because `SELECT *` emits columns in `FROM`-list order, so permuting the `FROM` list permutes
the columns of every row. DuckDB behaves the same way, and the full result of the query was checked
against DuckDB and matched byte for byte.

## 3. Reflections

### 3.1 The work

`git diff --stat` across the three parts:

| part | tags | files | insertions |
|---|---|---|---|
| Part 1 | initial commit to v0.6 | 72 | 5,134 |
| Part 2 | v0.6 to v0.8 | 44 | 1,835 |
| Part 3 | v0.8 to v1.0 | 52 | 3,084 |

Part 3 is larger than Part 2 and smaller than Part 1. Of its 3,084 inserted lines, 986 are main
sources across 19 files and 1,074 are tests across 18 files, with the rest in documents and
benchmark scripts. The engine grew from 34 main classes to 42 and the test suite from 20 files to
27, which is 174 tests.

Most of it was genuinely new. Five main classes did not exist before: `HashJoinOperator`,
`JoinOrder`, `Estimator`, `TableStats`, and `ProjectOperator`, plus `JoinMode` and `JoinedSchema`.
Nothing in Parts 1 and 2 had anything to say about them.

Three changes were rework, and each came from a decision that had not anticipated joins.

The first is the row. A row is `Object[]`, a position-indexed array, which was the right choice for
one table. With several tables a column name must be resolved to a table and to an index in a
concatenated row, and both the binder and the planner need that answer. `JoinedSchema` exists only
because the row carries no names.

The second is the operator contract, and it cost the most. Week 10's planner folded the `FROM` list
from left to right, so the layout of the output row was always the `FROM`-list order. Week 11 broke
that. Once the smaller input builds the hash table, the entering table's columns can land in front
of everything joined so far, and the layout becomes a property of the chosen plan. The planner now
tracks the layout as it folds, the key of each join is read off that layout, and a `ProjectOperator`
puts the columns back into `FROM`-list order when the plan did not produce them that way. That
operator exists only because `SELECT *` must not expose the plan.

The third is the catalog. `Catalog.Summary` gained a field, which is a small change in itself and a
larger question about what a missing statistic means. That question was already asked in week 6 and
answered again in Section 1.2.

The Part 1 decision that helped most was keeping the statistics in the catalog. Adding NDV was a
field on an existing record, computed in an existing pass, read through an existing method. The
decision that helped second was the Volcano operator interface, which absorbed a hash join and a
projection without changing.

### 3.2 The trust

The engine now stores data, survives concurrent writers, joins four tables, and reorders plans, and
most of its lines were written by AI. The honest answer to how much we trust a `SELECT` result today
is: more than in week 1, for reasons we can name, and not enough to run anything on it that matters.

The evidence divides into three kinds, and they are not equally convincing.

The **test suite**, 174 tests, is the weakest of the three as evidence of correctness, and Part 2
taught us why. A four-thread stress test passed against an engine we had deliberately broken. A test
that cannot fail is worse than no test, because it is counted as coverage. What the suite does prove
is that a change did not break a behaviour someone once wrote down, which is a different and more
modest claim.

The **DuckDB differential checks** are the strongest. The full 100,000-row result of the benchmark
query matched DuckDB byte for byte, and so did all four testbed queries of week 10. This is
convincing because the oracle was not written by us, does not share our bugs, and disagrees loudly.
It is also narrow: it checks the answer, not the plan, and only on the queries we thought to run.

The **benchmark** turned out to be evidence of a kind we did not expect. It made two claims
checkable that no test asserts: that reordering the plan does not change the rows, checked on
100,000 of them, and that the estimates are wrong in a way that can be computed in advance rather
than merely observed. Being able to predict 1.504 and 2.261 from the merge rule and then measure
1.504 and 2.262 is a stronger statement about our understanding of the engine than any assertion in
the suite.

The single addition from lecture 8 that would raise our trust the most is **property-based testing
with a random query generator**, in the style of SQLite's fuzzers. Every check we run today uses
queries we wrote by hand, which means the engine is only tested on the shapes we thought of. A
generator that produces random schemas, random data, and random three-table and four-table joins,
runs each one through our engine and through DuckDB, and compares sorted output, would test the
binder, the planner, the estimator, and the operators together on inputs nobody chose. Metamorphic
testing is the natural companion: the same query under `-j syntax` and `-j optimized` must return
the same rows, which is a property that needs no oracle at all and which we currently assert on
exactly two queries.

In week 1 our trust rested on nothing but the fact that the code compiled. Today it rests on an
oracle we did not write and on a benchmark whose numbers we could predict. That is a real change,
and it is still a long way from the confidence a database needs.

### 3.3 AI usage

<!-- Rewrite this section in your own voice before submitting: the exercise asks for your
     reflection, not the assistant's. The facts below are what the repository and this session
     record; the judgements are yours to make. -->

The use of AI in Part 3 differed from Parts 1 and 2 in one respect that follows from the size of
the change. In Part 1 the assistant drafted classes and we reviewed them. In Part 2 the most useful
exchange was a design review before any code existed. In Part 3 the features cut across the engine:
NDV touches the catalog, the storage engine, and the planner; the build-side choice touches the
planner, the operator, and the output. A prompt that describes one class was no longer enough, and
the working unit became the design document. `docs/optimizer-design.md` was written before the
implementation and the implementation followed it, which made review possible at the level of
decisions rather than of lines.

Two specific corrections are worth recording, because both were cases where the assistant's first
answer was wrong in a way that reads as confident.

The first was a claim about rolling back. The assistant wrote that a `FAIL_ON_UNKNOWN_PROPERTIES`
setting it had added was what allowed an older release to read a newer catalog. Testing the actual
v0.10 reader showed that it reads the new catalog because Jackson ignores unknown properties by
default, and that the added line changed nothing. The line was removed and the design document now
records the real reason, along with a test that pins the behaviour.

The second was the benchmark itself. The first design followed the exercise sheet's star schema and
produced a 13% difference with overlapping spreads. The diagnosis, that a unique dimension key caps
the intermediate result at the size of the fact table and that no scale removes the cap, was reached
by measuring the scan floor rather than by reasoning about it in advance. The exercise sheet has
since been changed.

## 4. What Part 3 deliberately does not do

- No histograms. NDV and min/max assume uniformity, and a skewed join key is where these estimates
  fail. An equi-depth histogram per column is the next statistic and fits in the same record.
- No sketches. The merge rule takes a lower bound where a HyperLogLog would merge exactly, and
  Section 2.4 measures what that bound costs.
- No cost model. Plans are ranked by cardinality alone, so the planner cannot prefer a cheaper join
  method or a plan that reads fewer bytes. There is one join method and one access path.
- No bushy plans, and no re-optimization. The plan is chosen once, before any row is read, and
  nothing measured at run time changes it, however far the first join lands from its estimate.
- No sideways information passing. Both fact tables are scanned in full even when the filter has
  already reduced the dimension to 10 rows, which is the floor Section 2.3 identifies and the single
  change that would most improve this query.

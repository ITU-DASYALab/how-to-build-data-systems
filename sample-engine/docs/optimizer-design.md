# Optimizer Design

How to Build Data Systems, Fall 2026, Part 3.

This document describes the design of the catalog statistics, the cardinality estimator, and the
join order the planner derives from them. It continues `docs/storage-design.md`, which describes
the catalog, and `docs/transactions-design.md`, which describes the snapshot against which every
estimate is computed.

Week 10 treated the `FROM` list as the plan and joined tables from left to right. In this part, the
`FROM` list stops being the plan. The planner estimates the output of each join and chooses an order
that aims to keep intermediate results small. The old behavior stays available as `-j syntax`.
Under that flag, the engine executes the `FROM` list left to right, which also lets week 12 force a
specific join order.

The design is implemented in four classes. `TableStats` represents what the planner knows about one
table. `Estimator` contains the cardinality formulas as pure functions. `JoinOrder` searches over
those formulas. `Planner` turns the chosen order into operators.

## 1. Which statistics

Two numbers per table and one number per column:

- the row count of every partition, which the catalog has held since week 2,
- the min and max of every column in every partition, which it has held just as long, and
- **NDV**, the number of distinct values of every column in every partition, which is new this week.

Row counts alone cannot rank joins. Any equi-join between the same two tables gets the same estimate
from `|R|` and `|S|`, so the planner has no basis for choosing one join before another. Min/max
summaries answer a different question. They say whether a partition may contain a matching value, not
how many rows that value matches. NDV is the smallest additional statistic that makes the lecture 10
equi-join formula computable. It is collected during `COPY`, next to the existing summaries.

`Values.summarize` computes NDV exactly with a `HashSet` per column per partition. At course scale,
a partition contains at most 1024 rows, and the set is discarded as soon as the summary is written.
The cost is therefore one pass over data that is already in memory. At much larger scale, this
approach does not hold. A distinct-value sketch such as HyperLogLog would bound memory to a few
kilobytes per column and typically gives about 2% relative error at standard precision. Section 3
gives a second reason why such a sketch is the natural upgrade.

## 2. Where they live

In the catalog, in the partition summary that already holds min and max:

```java
record Summary(String min, String max, long ndv)
```

The argument is the same one already made for min and max in the storage design. The planner reads
this statistic before it opens any data file, so the statistic belongs in the catalog rather than in
the data files themselves. NDV is read from the same record and at the same time as min and max, so
it belongs in the same summary.

A partition NDV counts values in one partition. The catalog does not store a table-level NDV. A
table is a list of partitions that changes on every commit, so a stored table-level number would
need maintenance on every `COPY` and every `DELETE`. Instead, the planner derives table NDVs per
statement from the partitions that survive pruning. This is also the correct scope. If a predicate
prunes half the partitions, then statistics from those partitions should not influence the estimate.

## 3. How per-partition NDVs merge

The rule is the maximum:

```java
long mergeNdv(long left, long right) { return Math.max(left, right); }
```

merged over the partitions the statement reads and then clamped to their total row count.

Min and max merge exactly, because the minimum of the minima is the minimum. NDV does not merge
exactly. The same value may appear in many partitions. A table-level NDV therefore lies between two
bounds: the largest per-partition NDV if all partitions contain the same value set, and the sum of
all per-partition NDVs if the partitions are disjoint.

This design uses the lower bound, for two reasons.

First, the sum is unstable with respect to partitioning. If the engine halves the partition size,
then repeated values are counted in more partitions and the sum increases even though the table does
not change. The maximum behaves better. As partitions grow, it tends to move toward the true NDV. A
statistic that changes with `maxRowsPerPartition` would make join order depend on a storage setting,
which is not desirable.

Second, the maximum is often exact, or close to exact, for the columns that matter most: join keys.
On the foreign-key side of a join, the domain is often small. A partition of `orders` with around a
thousand rows will usually already contain most of the few hundred customer keys, so its
per-partition NDV is close to the table-level NDV. The maximum is weakest in the opposite case, a
unique key spread across many partitions, where it underestimates by roughly the number of
partitions. In that case the sum would be exact, so neither rule is generally correct. A sketch that
merges exactly is the real solution. This is the second reason HyperLogLog is the natural upgrade.

The direction of the error matters for Section 5. If NDV is underestimated, then the join estimate
is overestimated because NDV appears in the denominator. The heuristic is therefore biased toward
believing joins are larger than they are. That bias is conservative for a planner whose goal is to
avoid large intermediate results, but it is only a bias, not a guarantee. The greedy rule compares
estimates against each other, so only uneven error changes the chosen order.

## 4. Rolling forward and rolling back

A table copied before this release has no NDV. When the catalog reads such a partition, Jackson
deserializes the missing `long` field as `0`. This is safe because `0` cannot be a real NDV. Every
partition contains at least one row, so every collected NDV is at least `1`. The engine can
therefore distinguish missing statistics from real ones.

`TableStats.ndv` replaces a merged NDV of `0` with the row count of that column's table slice. This
is the largest NDV the column could have, so it corresponds to assuming uniqueness. It is the
optimistic default. The pessimistic alternative, assuming a single distinct value, would make every
join on that column look like a cross product and would push an unanalyzed table to the end of every
plan. The optimistic default degrades to the estimate a key join would get, which is a plan the
engine would already accept. In both cases the remedy is simple: run `COPY` again, or copy the table
into a new table, so that all written partitions carry NDV.

The mixed case follows directly from the merge rule of Section 3. A table with old and new
partitions merges `0` with real counts. The maximum ignores the zeros, and the result is still a
lower bound on the table-level NDV because the old partitions can only contribute additional
distinct values. No special case is needed.

Rollback is the symmetric question, but it is decided by the release being rolled back to. The only
question for v0.10 is what its reader does when it sees a field it does not know.

It ignores the field. v0.10's `Summary` record contains only `(min, max)`. Its Jackson mapper does
not change the handling of unknown properties, and Jackson 3 ignores unknown properties by default.
Reading a v0.11 summary through the v0.10 reader therefore yields `Summary[min=1, max=3]` rather
than an error. Rolling v0.11 back to v0.10 loses the statistic but not the table. If the rolled-back
session writes the catalog, it drops `ndv` from the summaries it writes. Rolling forward again then
requires running `COPY` again, which is the same remedy as for older tables.

This rollback behavior depends on a library default rather than on an explicit decision in either
release. That is worth documenting, but not worth changing here. Changing the flag in this release
would not alter the behavior of already shipped versions, and v0.10 cannot be changed now. What is
worth adding is a test. `CatalogTest` reads a catalog that contains fields this release does not
know and expects them to be ignored. If a future Jackson upgrade changes the default, the failure
then appears in a unit test that names the reason.

## 5. The estimator

`Estimator` contains three formulas as pure functions over catalog values. None of them opens a
file, so each can be unit-tested with hand-written statistics.

**Base table.** The row counts of the partitions that survive pruning, added up:

```
|R| = Σ rowCount(p)   over the partitions p of R that survive pruning
```

This is an equality, not an approximation. It is also the only exact estimate in this document. The
catalog stores each partition row count exactly, and pruning determines exactly which partitions are
read.

**Filter.** An equality filter keeps one value's worth of rows:

```
|σ(a = v) R| ≈ |R| / ndv(R.a)
```

This formula assumes uniform distribution. That assumption is standard, and it is also a standard
source of error on real data. For `<` and `>`, the engine uses a fixed selectivity of `1/3` instead
of interpolating from min and max. This is Selinger's constant from the 1979 System R paper for a
comparison against a compile-time unknown value. Interpolation would be more precise, and the
catalog already contains the min/max summaries needed for it. This design stays with the constant
because partition pruning usually dominates before the estimate matters, and a simple, defended
constant is better than an untested formula. Multiple filters compose by multiplication, which
assumes independence.

**Equi-join.** For the join predicate `R.a = S.b`, where `a` is a column of `R` and `b` a column of
`S`, the formula of lecture 10:

```
|R ⋈(R.a = S.b) S| ≈ |R| · |S| / max(ndv(R.a), ndv(S.b))
```

`R.a` and `S.b` are exactly the two columns in the predicate. The estimate depends on those columns,
which is why NDV is collected per column rather than per table. The same pair of tables joined on a
different column pair can therefore receive a different estimate. That distinction is what gives the
planner something to choose between.

The formula follows the containment assumption. The smaller domain is assumed to be contained in the
larger one, so every value in the smaller domain finds a match. The larger NDV appears in the
divisor because the smaller domain is the one assumed to match completely.

Two consequences should be recorded for week 12.

For a join whose left input is already an intermediate result, the NDV of a carried column is taken
from the base table that contributed it. This assumes that the join does not change the distribution
of surviving values. When a join drops rows, that assumption tends to overestimate NDV. Filters are
treated similarly. `Estimator.filtered` reduces the row count but leaves NDVs unchanged, so an
equality filter on a join key is invisible to later joins even though it leaves exactly one distinct
value.

All estimates are rounded to whole rows and clamped to at least `1` unless an input is truly empty.
A zero estimate would make a plan look free, and these formulas are not reliable enough to claim the
difference between zero rows and very few rows.

## 6. The heuristic

Greedy, smallest estimated intermediate result first, over left-deep plans:

1. Estimate every table after pruning and after the filters pushed into it.
2. Start from the join whose estimated output is smallest, over all join predicates.
3. Repeat: among the tables that a predicate connects to the tables already joined, add the one
   whose estimated join output is smallest.
4. The input with the smaller estimated size builds the hash table; the larger one probes it.

This is the lecture 10 baseline and corresponds to Fegaras' Greedy Operator Ordering (DEXA 1998)
with one join method and no cost model beyond cardinality. The main alternative at this scale is
exhaustive enumeration. With at most four tables there are at most 24 left-deep orders, so
Selinger-style dynamic programming would be cheap and would find the best plan allowed by the
estimates.
This design still chooses greedy. The reason is the point emphasized by Leis et al. in *How Good
Are Query Optimizers, Really?* (PVLDB 2015): optimizer quality is often limited more by estimate
quality than by search quality. A perfect search over weak estimates is still a search over weak
estimates. Greedy keeps the search small, easy to explain, and easy to reconstruct from the log. If
the engine later gains multiple join methods or a richer cost model, then this trade-off changes and
DPccp becomes the natural next algorithm.

Step 4 is separate from steps 2 and 3 because it directly affects memory use. The build side is
materialized into a `HashMap` during `open()`, so it is the side that must fit in memory. Building
on the smaller input keeps that footprint small.

**No cross products.** A table that no predicate connects to the tables already joined is never
chosen, at any step. If no candidate is connected, the query is rejected with an error naming the
tables that could not be reached. This is week 10's guardrail unchanged, and reordering does not
weaken it: the greedy loop only ever looks at predicates with exactly one endpoint outside the plan,
so a cross product cannot be picked even when nothing else is left.

**One predicate per join.** The join graph this engine plans is a tree: each table beyond the first
enters through exactly one predicate. A predicate left over when the order is complete is rejected
rather than applied as a filter over the join output. This is week 10's restriction seen from the
other side, and rejecting is the honest answer while the engine has no operator that would evaluate
the second predicate.

## 7. Column order, and the two flags

A reordered plan produces rows in join order. `SELECT *` must not expose that implementation detail.
Its output columns remain the concatenation of table schemas in `FROM`-list order, regardless of the
chosen join order, because that is what DuckDB returns and DuckDB is the oracle.

The planner therefore tracks a layout: the order in which table columns appear in an operator's
output row. When that layout differs from the `FROM` list, the planner places a `ProjectOperator` on
top to restore the user-visible order. If the layout already matches the `FROM` list, the projection
is skipped. The layout is also needed when choosing the build side of a hash join, because the join
key is an input-row index and that index changes when the smaller side builds.

The engine takes a flag:

- `-j optimized`, the default: the order of Section 6.
- `-j syntax`: the `FROM` list, left to right, with the intermediate result always building, which
  is week 10's plan exactly.

`-j syntax` is not only a debugging mode. It is how week 12 forces a join order. No hint syntax is
needed, and the benchmark queries do not need rewriting for another engine. A script can force an
order simply by writing the tables in that order in the `FROM` list. Estimates are still computed in
both modes, so a forced plan carries its own estimates into the log and can be compared with the
optimized plan.

## 8. Logging

Every statistic is logged when it is collected, and every estimate is logged when it is used.

`COPY` writes one line per column per partition, the NDV next to the min and max it was collected
with:

```
table=orders offset=8 column=o_custkey min=1 max=3 rows=4 ndv=3
```

The planner writes one line per combination it checks, which is what makes the choice reconstructible
rather than merely reported:

```
plan=orders table=customers join=o_custkey=c_custkey estRows=4
plan=orders table=products join=o_prodkey=p_prodkey estRows=4
plan=customers table=cities join=c_city=ct_city estRows=3
plan=customers;cities table=orders join=o_custkey=c_custkey estRows=4
```

Each executed join writes one line at `close()` with the planned estimate, the three actual row
counts, and the size of its hash table in keys:

```
tables=customers;cities estRows=3 rowsBuild=2 keys=2 rowsProbe=3 rowsOut=3
tables=customers;cities;orders estRows=4 rowsBuild=3 keys=3 rowsProbe=4 rowsOut=4
```

`keys` is how many distinct join-key values the `rowsBuild` rows collapsed into. It is the observed
counterpart of the NDV the estimate divided by, so the two can be compared directly on a join that
went wrong: `rowsBuild=1000 keys=2` is a skewed key, and the uniformity assumption of Section 5 is
what will have made the estimate too small.

The statement summary line records the chosen order and the planning mode:

```
statement=SELECT table=orders;customers;products;cities joinOrder=customers;cities;orders;products mode=optimized rowsOut=4 ...
```

Keeping `estRows` and `rowsOut` on the same line is the core measurement for Part 3. One line per
join is the simplest format that makes this measurement recoverable. As in week 5, every line is
associated with a statement through `statementNumber` in the MDC. The engine can therefore `COPY`
its own log and find the worst estimate of a run without repeating the full query text on each line.

When a field stores multiple values, they are separated with `;` rather than `,` because the log is
later read back as CSV by position.

## What Part 3 deliberately does not do

- No statistics maintained across commits. NDV is per partition and merged per statement, so a
  `DELETE` needs no statistics update at all: it drops partitions from the list and the merge sees a
  shorter list. The price is the merge on every plan, which is a loop over at most a few thousand
  numbers.
- No histograms. NDV plus min/max assumes uniformity, and a skewed join key is exactly where these
  estimates fail. An equi-depth histogram per column is the next statistic and it fits in the same
  summary record.
- No correlation between columns. Filters multiply, which is the independence assumption, and Leis
  et al. show it is the largest single source of estimation error on real data.
- No cost model. The heuristic ranks plans by cardinality alone, so it cannot prefer a cheaper join
  method or a plan that reads fewer bytes, because there is only one join method and one access path.
- No bushy plans. Left-deep only, as in week 10, which is also the space Selinger's dynamic
  programming searched.
- No re-optimization. The plan is chosen once, from statistics, and nothing that happens at run time
  changes it, however far the first join's `rowsOut` lands from its `estRows`.

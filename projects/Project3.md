# Project 3: Joins and Plan Rearrangement

How to Build Data Systems – Fall 2026

*This page is a summary. The real work, many more details, and the deliverables are defined in the weekly exercise sheets.*

**Objective.** The engine learns multi-table joins, and with them the course's closing insight: a query plan can be rearranged from metadata alone. Join order is a choice, and statistics make it an informed one. The grammar adds table lists and `AND`, a hash join operator executes chains of at least four tables, and the planner first joins in `FROM`-list order, then orders joins by expected intermediate size, estimated from statistics collected at `COPY` time. Estimated and actual sizes go to the log, and the closing benchmark measures how much join order matters on your own engine, analyzed through the engine's own joins. This project builds on your Part 2 repository.

```sql
SELECT * FROM orders, shipments, customers
WHERE o_custname = s_custname AND s_custname = c_name AND c_city = 'city042';
```

**The exercises.** One per week.

| Week of | Exercise | You build |
|---|---|---|
| Nov 12 | 10: Multi-Table Hash Joins | Table lists and AND in the grammar, the join graph, hash joins in FROM-list order |
| Nov 19 | 11: The Join Optimizer | NDV statistics, cardinality estimates, join ordering, the order-forcing flag |
| Nov 26 | 12: The Join-Order Benchmark and the Project 3 Report | The benchmark (min, max, optimized), the report, v1.0 |

**Deliverables.** Hand-in on Dec 3, identical to Exercise 12's definition of done:

- [ ] Benchmark run as designed: script and seed committed, min, max, and optimized configurations, at least 5 executions each, median and spread, conditions stated.
- [ ] At least one benchmark analysis executed through the engine's own joins.
- [ ] Runtime chart with labeled axes and units; estimated vs. actual intermediate sizes reported.
- [ ] Report of 4–6 pages, submitted via LearnIT.
- [ ] Tag `v1.0` pushed, green in CI.
- [ ] Demo ready (optional).

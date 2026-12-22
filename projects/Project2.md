# Project 2: Deletes and Light-Weight Transactions

How to Build Data Systems – Fall 2026

*This page is a summary. The real work, many more details, and the deliverables are defined in the weekly exercise sheets.*

**Objective.** Make the engine safely mutable. Partitions stay immutable: a `DELETE` rewrites the affected partitions into new ones and commits by atomically re-pointing the versioned catalog, and repeated `COPY` appends new partitions through the same mechanism. Every statement is an auto-commit transaction. A query reads the snapshot that was current when it started, so concurrent writes never disturb running reads. When two writers race to advance the same table version, the engine detects the conflict and the first committer wins. Dogfooding grows with the engine: rotated log files are re-ingested with repeated `COPY`, and old lines are retired with `DELETE`. This project builds on your Part 1 repository.

```sql
DELETE FROM trips WHERE city = 'Aarhus';
COPY trips FROM 'trips_february.csv';
```

**The exercises.** One per week.

| Week of | Exercise | You build |
|---|---|---|
| Oct 22 | 7: DELETE, Copy-on-Write, and a Versioned Catalog | Copy-on-write deletes, catalog versioning, repeated COPY |
| Oct 29 | 8: Concurrent Writers and Conflict Detection | Snapshot pinning, commit validation, the two-writer test |
| Nov 5 | 9: Project 2 Report and Demo | The conflict evidence, the report |

**Deliverables.** Hand-in on Nov 12, identical to Exercise 9's definition of done:

- [ ] Conflict evidence generated from your own engine.
- [ ] Report of 3–5 pages, submitted via LearnIT.
- [ ] Demo ready (optional).

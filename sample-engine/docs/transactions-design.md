# Transactions Design

How to Build Data Systems, Fall 2026, Part 2.

This document records the decisions behind versioning, commit, `DELETE`, and the two writers that run
at once, and the reasoning for each. It continues `docs/storage-design.md`, which describes the
storage layer these decisions build on, and where Part 1 predicted something different the difference
is named below.

The property everything rests on is the one Part 1 already had: a partition is immutable. Once its
bytes are in a data file they are never modified, so a `DELETE` cannot change what a running reader
sees, and the only thing a commit has to make atomic is metadata.

Three classes carry the design. `TableVersions` holds one table's committed versions and the tail of
its data file, `Snapshot` is one version pinned by one statement, and `Catalog` is unchanged in role
but now records a version number per table. `StorageEngine` keeps a `ConcurrentHashMap` from table
name to `TableVersions` and is the only place a commit happens.

## 1. Versioning

A version belongs to a table, not to the engine. The counter is the key of a map:

```java
ConcurrentHashMap<Integer, List<Catalog.Partition>> partitionsByVersion
```

one map per table, inside `TableVersions`. A version *is* an entry of that map: the number and the
partition list that number makes visible. `CREATE TABLE` inserts version 0 with no partitions, and
every committed `COPY` or `DELETE` inserts the next number with a new list. The schema is not part of
a version, because no statement in the language changes it.

The metadata lives in main memory while the engine runs. Nothing about a version reaches disk until
the engine closes, which is what makes a commit cost one map insert. The exercise offers one
rewritten catalog file, one file per version, and memory only; we take memory only, and pay for it in
Section 4.

The partition list of a version is immutable and is built by copying the list of the version it
succeeds, not the partitions in it. A carried partition is the same `Catalog.Partition` record in
both versions, so an extra retained version costs one array of references, not a second copy of the
metadata it shares.

## 2. Commit

A commit is one `putIfAbsent`:

```java
int commit(int base, List<Catalog.Partition> partitions) {
    int version = base + 1;
    if (partitionsByVersion.putIfAbsent(version, List.copyOf(partitions)) != null) {
        throw new IllegalStateException("version already committed: table=" + name + " version=" + version);
    }
    return version;
}
```

That single call is the whole of the atomicity argument in one JVM. `ConcurrentHashMap` inserts a key
or finds it taken, with no window in between, so a version becomes visible as a whole or not at all.
A statement that wrote partitions and then failed to insert has published nothing: no list points at
its bytes, and no reader can reach them.

Everything before the insert is preparation and is done outside any lock. The rows are read from
partitions nobody will modify, the new partitions are appended to the end of the data file, and only
then does the commit happen. A reader of an older version is never blocked by any of it, because no
key is ever replaced or removed.

The insert also decides what happens when two writers start from the same base version: the second
one finds `base + 1` taken and throws. Week 8 turns that throw into a `ConflictException` that names
the two versions and that the loser can retry; the atomic step it needs is already here.

On disk, atomicity is a question we do not have to answer. The catalog file is written once, by
`StorageEngine.close()`, when no statement is running. A crash before that loses whatever the session
committed, which is the cost of the in-memory choice and is stated plainly in Section 4.

## 3. Snapshot

A statement pins a `Snapshot` when it starts and reads no metadata again:

```java
Snapshot snapshot() {
    int version = latestVersion();
    return new Snapshot(name, version, partitionsByVersion.get(version));
}
```

`latestVersion()` is the highest key of the map. A commit landing between the two lines cannot corrupt
the result: the key that was highest is still there with the list it was committed with, so the
snapshot is a version that existed rather than a mixture of two. The worst case is that a statement
misses a version committed a microsecond before it looked, which is indistinguishable from having
started a microsecond earlier.

The snapshot carries the partition list itself, with offsets and row counts, not an index into
whatever the engine holds later. `ScanOperator` reads through it, so a commit during a scan changes
nothing about the rows the scan returns, and `StorageEngine.delete` rewrites through it, so the
rewrite set a plan computed is still the set the commit is based on.

Pinning happens when the plan is built, in `Planner.plan`, and for a `DELETE` in the executor before
the planner is asked anything. In this engine a statement does nothing between arriving and being
planned, so plan time and statement start are the same moment.

## 4. Retention

Every version of every table is kept for the life of the engine process. Nothing is ever evicted,
which means the question of whether a version is still in use never has to be answered: no reference
counting, no list of running statements, no retention window. A statement that holds a snapshot holds
the partition list itself, so even a hypothetical eviction of the map entry would not take its rows
away.

This is the cheapest design to get right and the most wasteful to run. A long session that deletes
repeatedly accumulates one list per commit. The waste is bounded by what Section 1 noted, one array
of references per version rather than a copy of the metadata, but it is unbounded in time, and it is
the first thing to fix if the engine ever becomes a server rather than a script runner. The fix has a
shape: a version can be dropped once no snapshot references it, which is what a reference count on
`Snapshot` would tell us.

On disk, only the newest version of each table survives. `close()` writes one `Catalog.Table` per
table, with its version number and that version's partitions, sorted by table name so that the file
is a function of its content. A restart reads that file and makes each table's stored version the
first key of the new run's map, so the numbers continue where the last session stopped rather than
restarting at 0.

A statement can therefore never ask for a version that is gone. Within a session every version is
present, and across sessions a snapshot cannot survive to ask.

## 5. The rewrite set

One method, `Planner.partitionsToRead`, answers the question for both statements that read a table:

```java
public List<Integer> partitionsToRead(Snapshot snapshot, Optional<Predicate> where)
```

It returns the partitions whose min and max summaries say they may hold a matching row. A `SELECT`
reads exactly those and prunes the rest. A `DELETE` rewrites exactly those and carries the rest over.
The two are the same decision seen from opposite sides, so they are not two pieces of code that must
be kept in agreement. The log line the method writes says `decision=READ` or `decision=PRUNED` in both
cases, because the decision is about the partition, not about the statement asking.

A partition that survives pruning but turns out to hold no matching row is carried over, not copied.
Only a partition that actually loses a row is rewritten, and the carried entry in the new version is
the record the old version already had, with the offset it already had. This costs a comparison per
partition and saves a full copy of it, and it is what makes Section 6 fall out of the same rule
rather than being a special case.

`StorageEngine.delete` takes the rewrite set as an argument along with the row test, so the storage
layer never re-derives a decision the planner has taken. What it does is the part that is genuinely
storage: read each partition of the set, keep the rows the test rejects, append them as one new
partition, and put that partition where the old one was. A partition all of whose rows match leaves
no successor and disappears from the list.

## 6. New version

A `DELETE` that rewrites no partition commits nothing. The table stays at the version the statement
read, and the summary line reports that version with `rowsDeleted=0`.

The rule is not about the predicate but about the outcome: a `DELETE` whose predicate prunes every
partition and one whose predicate survives pruning but matches no row are the same case, because
neither produced a partition to commit. Committing an identical list under a new number would be
correct but would give the version number a second meaning, "someone tried", next to the one it has,
"the table changed here".

A `COPY` always commits, including a `COPY` of an empty file, which adds no partitions. This is the
one asymmetry in the design. It follows the exercise's rule that every committed `COPY` increments
the version, and an empty input file is rare enough that a special case for it would cost more
attention than it saves.

## 7. Partition placement

New partitions go at the end of the table's single data file, whether a `COPY` or a `DELETE` wrote
them. There is one file per table and it only ever grows.

Offsets in the catalog are absolute, and where a partition goes is decided before a byte of it is
written. A writer serializes one partition into memory, reserves that many bytes from the table's
tail, and writes them at the offset the reservation returned:

```java
long offset = table.reserve(bytes.length);
writeAt(channel, offset, bytes);
```

The eight-byte header is written once, when the engine first learns of a table, so no append has a
first-writer special case left to handle. A carried partition needs nothing done to it at all, which
is the point: its offset stays valid because nothing before it in the file has moved.

Part 1's storage design predicted the opposite, that a second `COPY` would write its own file and
that `Partition` would grow a file name. Appending turned out to need no change to `Partition` and no
change to the reader, so the prediction was wrong in a cheap direction. A file per commit would give
back space by deleting whole files instead of leaving holes, and it is the natural next step if the
holes ever matter.

## 8. Concurrent writers

Two statements may work on one table at the same time, and the engine holds no lock while they do.
Everything they contend for moves by a single atomic step, and there are exactly two such steps.

**Where the bytes go** is one `getAndAdd` on the table's tail, an `AtomicLong` in `TableVersions` that
starts at the size the data file has when the engine opens it. A reservation hands its caller a run of
bytes that no other writer can be handed, so two writers appending at once own disjoint ranges and
write into them by offset with a positional write. This is correctness by construction rather than by
exclusion: no schedule of the two threads can put one writer's partition on top of another's, because
neither writer's offset was ever read from a file the other one was changing.

The obvious alternative, taking the file's size at append time, is wrong under concurrency and wrong
in a way that outlives the statement that caused it. Two writers that both measure a file of 1000
bytes both record 1000 as their partition's offset, and the one that writes second silently takes
bytes the first one committed. The loser of the version race is not the only victim: the corrupted
catalog entry can just as easily be the winner's, and it reads back as wrong numbers for a `LONG`
column and as a hard failure for a `STRING`, whose length prefix is then garbage. Winning the commit
and having a correct offset are independent races, which is the whole argument for reserving.

**Which version wins** is the `putIfAbsent` of Section 2, unchanged. Version numbers are dense, so a
taken `base + 1` means exactly one thing, that another statement committed while this one worked.
First committer wins. The loser throws a `ConflictException`, having published nothing, and the
conflict is logged where it is detected:

```
ERROR TableVersions - conflict table=trips base=1 current=2
```

The rows the loser appended stay in the data file as orphans, which is the same kind of unreachable
byte a crash between the append and the commit leaves behind, so the analysis below covers both.

A conflict is a clean failure, and that is worth more than it sounds. Nothing about the loser's work
was half applied, so rerunning the statement on a fresh snapshot simply succeeds; the test with four
concurrent copies has each of them retry that way, and all four end up in the table.

This makes two threads of one JVM safe, and that is where the guarantee stops. Two engine processes
on one data directory are not safe and are not meant to be: each has its own tail, its own version
map, and its own last-writer-wins over `catalog.json`. One process per data directory is the
assumption the rest of the design rests on.

## 9. Forcing an interleaving

A concurrency test that waits for a race to happen is slow, and it passes for the wrong reason far
more often than it fails. Both concurrency tests here force the interleaving instead, through two
package-private hooks on `StorageEngine` that do nothing at all in production:

```java
Runnable beforeCommit = () -> { };
Runnable beforeWrite = () -> { };
```

A test parks one writer in a hook on a latch, runs the other writer to completion, and then releases
it. The two moments are the ones the design's claims are about: `beforeCommit` is where a writer's
base version can go stale, and `beforeWrite` is the gap between reserving bytes and filling them,
which is the only window in which two appends can overlap. Without the second hook the append race
cannot be reproduced at all, because a writer otherwise reserves and writes in one breath; a test that
merely runs several copies on several threads passes just as happily on an engine that measures the
file instead of reserving. Every `await` carries a timeout, so an engine that never arrives fails the
test instead of hanging CI.

The snapshot test needs no threads whatsoever. A scan is opened, a whole `DELETE` runs on the same
thread, and the scan is then drained. It returns the rows of the version it pinned, the deleted row
among them, because the partition holding that row was never modified.

## Orphaned and dead bytes

Two kinds of unreachable bytes accumulate, and they are worth separating.

Bytes a committed version has superseded are dead but accounted for: the partitions a `DELETE`
replaced are still in the file, and still reachable through the older versions in memory that point at
them. After a restart, only the newest version survives, and they become unreachable for good.

Bytes written by a statement that never committed are orphans: a crash after the append and before
the map insert leaves a run of rows that no catalog entry has ever named. They are invisible, because
visibility comes from the partition list alone, and they are harmless except for the space.

Both are found the same way. Take the newest version's partitions, sort them by offset, and compute
each one's length from its row count and the schema. Every stretch of the file not covered by a
partition is dead or orphaned, and the total is the space a compaction would reclaim. Compaction
itself is the operation this engine does not have: write the live partitions to a new file, commit a
version whose partitions point at it, and delete the old file once no snapshot references it.

## Logging

Every summary line records the version the statement committed or read:

```
statement=CREATE_TABLE table=trips version=0 durationMs=2
statement=COPY table=trips rows=8 partitions=1 version=1 durationMs=9
statement=COPY table=trips rows=8 partitions=1 version=2 durationMs=2
statement=DELETE table=trips rowsDeleted=4 partitionsRewritten=2 partitionsCarried=0 version=3 durationMs=7
statement=SELECT table=trips rowsOut=6 partitionsRead=2 partitionsPruned=0 version=3 durationMs=8
```

`partitionsRewritten` counts the partitions that actually lost a row, and `partitionsCarried` all the
others, so the two always sum to the partitions of the version the statement read. A `DELETE` that
changes nothing is visible as `rowsDeleted=0` next to an unchanged version number.

Below the summary lines, the scan records the version it read and the min/max lines record the offset
of the partition they describe rather than its number. A partition's number is its position in one
version's list, and a partition outlives that list; its offset does not change.

A conflict is the one place where the log needs more than one line to be read, and where week 1's
`threadId` column finally earns its keep. Two writers appear as two thread ids, the winner's summary
line carries the version it committed, and the loser has no summary line at all, only an `ERROR`
naming the two versions:

```
ERROR TableVersions - conflict table=trips base=1 current=2
```

The line is comma-free because the log is CSV; the exception's message, which says the same thing in
prose, goes to stderr for the person who typed the statement.

Two writers share a session and differ in their thread, which is what makes the pair of them readable
as one story. That does not happen by itself. `sessionId` and `statementNumber` come from the MDC,
which belongs to one thread, so a writer running on a thread the front door never touched would write
both fields empty. In a CSV read back by position an empty `statementNumber` is not a gap in a line
but a line the engine can no longer parse, and one of them makes the whole log unreadable to its own
`COPY`. The engine therefore keeps its session and puts it on any thread that writes through it,
numbering such a statement 0, as the start and stop lines are numbered.

This is the whole of the evidence, and it comes from the two-writer test rather than from the front
door. `Engine` runs a script's statements one after another on one thread, so no pair of them can
race and the `failed type=ConflictException` line that week 5's error census would pick up never
appears in a normal run. Concurrency is something the engine supports and the CLI does not yet ask
for, which is worth stating plainly rather than leaving for a reader to discover from an empty grep.

## What Part 2 deliberately does not do

- No conflict resolution beyond aborting. The loser of a race throws away work that is usually still
  valid: a `COPY` only adds partitions and a `DELETE` only rewrites existing ones, so two copies never
  touch the same partitions and most `DELETE`/`COPY` pairs do not either. Rebasing such a loser onto
  the winner's version, and aborting only when the two rewrite sets actually intersect, is the next
  strategy and the one the extra credit asks for. It costs an intersection test on partition offsets
  and a retry loop around the commit.
- No durability. A crash loses the session, because the catalog is written only on close.
- No safety across processes, as Section 8 states: the guarantee covers threads of one JVM.
- No compaction and no orphan collection, only the analysis above of how they would work. A conflict
  now produces orphans on purpose rather than only after a crash, which makes the collector worth
  more than it was in week 7.
- No `UPDATE`. It would be a `DELETE` and a `COPY` in one commit, and the machinery here would carry
  it, but the language does not have it.

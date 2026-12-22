# Project 2: Versioned Metadata and Two Writers

Team Sample Solution. How to Build Data Systems, Fall 2026.

Part 2 gave the engine `DELETE`, a version per table, and the ability to run two writers at once
without a lock between them. No partition is ever modified: a `DELETE` rewrites the partitions that
lose a row and carries the rest over unchanged, and a commit publishes the result by inserting one
key into a map. This report explains what a version is, shows one conflict end to end from the
engine's own log, and reflects on what concurrency cost the storage layer. It distils the design
record in `docs/transactions-design.md`.

## 1. Versioning

### 1.1 A version is an entry in a map

The version counter is not a field that a statement increments. A version *is* a key of

```java
ConcurrentHashMap<Integer, List<Catalog.Partition>> partitionsByVersion
```

one map per table, held by `TableVersions`. The value is the partition list that the version makes
visible. `CREATE TABLE` inserts version 0 with no partitions, and every committed `COPY` or `DELETE`
inserts the next number with a new list. The schema is not part of a version, because no statement in
our language changes it.

Two consequences follow from this shape. First, the highest key is the newest version, so reading the
current state is a lookup rather than a lock. Second, a partition list is immutable once committed
and is built by copying the *list* of the version it succeeds, not the partitions in it. A carried
partition is the same `Catalog.Partition` record in both versions, so keeping an old version costs one
array of references, not a second copy of the metadata.

Metadata lives in main memory while the engine runs. `catalog.json` is written once, by
`StorageEngine.close()`, and holds only the newest version of each table. That is what makes a commit
cost one map insert, and section 3.2 states what it costs in durability.

### 1.2 The commit

A commit is one call:

```java
int version = base + 1;
if (partitionsByVersion.putIfAbsent(version, List.copyOf(partitions)) != null) {
    throw new ConflictException(name, base, latestVersion());
}
```

`ConcurrentHashMap.putIfAbsent` either inserts the key or reports that it was taken, with no window
in between, so a version becomes visible as a whole or not at all. Everything before this line is
preparation done outside any lock: rows are read from partitions nobody will modify, and new
partitions are appended to the data file. A statement that wrote partitions and then failed to insert
has published nothing, because no list points at its bytes.

The same call is also the conflict check. Version numbers are dense, so a taken `base + 1` means
exactly one thing: another statement committed while this one was working. We therefore did not need
a separate validation step, and we did not need `synchronized` around the commit.

### 1.3 Worked example: one `DELETE`, version 2 to 3

A table with two partitions, the first loaded from `trips.csv` and the second from a two-row file
that contains no Esbjerg row. Before the delete, `catalog.json` reads, with each partition's three
summaries folded onto one line to save space:

```json
"version" : 2,
"partitions" : [ {
  "offset" : 8,   "rowCount" : 8,
  "summaries" : [ {"min":"Aalborg","max":"Roskilde"}, {"min":"12","max":"299"}, {"min":"23.5","max":"450.25"} ]
}, {
  "offset" : 232, "rowCount" : 2,
  "summaries" : [ {"min":"Aarhus","max":"Odense"},    {"min":"95","max":"187"}, {"min":"120.75","max":"301.0"} ]
} ]
```

After `DELETE FROM trips WHERE city = 'Esbjerg'`:

```json
"version" : 3,
"partitions" : [ {
  "offset" : 284, "rowCount" : 7,
  "summaries" : [ {"min":"Aalborg","max":"Roskilde"}, {"min":"12","max":"210"}, {"min":"23.5","max":"340.5"} ]
}, {
  "offset" : 232, "rowCount" : 2,
  "summaries" : [ {"min":"Aarhus","max":"Odense"},    {"min":"95","max":"187"}, {"min":"120.75","max":"301.0"} ]
} ]
```

Three things changed and one deliberately did not. The version moved from 2 to 3. The first partition
was rewritten: its seven surviving rows were appended at offset 284, and its summaries tightened,
`distance` from a maximum of 299 to 210 and `price` from 450.25 to 340.5, because the deleted row
held the largest of both. The second partition is byte for byte the entry it was, offset 232 included.

That second partition is the interesting case, and it is not the one pruning explains. `Esbjerg`
sorts between `Aarhus` and `Odense`, so its summaries did not rule it out and the planner logged
`decision=READ` for it. The engine read it, found that no row matched, and carried the original entry
over instead of writing an identical copy of it. Pruning decides which partitions are read; only
losing a row decides which are rewritten. A partition can survive the first test and still be carried
by the second, which is what keeps a `DELETE` from rewriting a table it barely touches.

What did not change is the old first partition. Its 224 bytes are still at offset 8 in the data file,
which is 481 bytes long while only 249 bytes of it are reachable from version 3. One deleted row out
of ten left 47 percent of the file dead. This is the price of never modifying a partition, and it is
why compaction is the first thing this design would need in order to run for a long time.

## 2. Conflict detection

### 2.1 The interleaving

The evidence below comes from the test `abortsTheDeleteWhoseTableMovedWhileItWorked`, which forces
the interleaving with two latches and a hook rather than waiting for it. A `DELETE` runs on a
background thread and is parked immediately before its commit. A `COPY` then runs to completion on
the main thread. The `DELETE` is released and validates.

Both writers pinned version 1. The `COPY` committed first and became version 2. The `DELETE` then
asked for version 2 as well, found it taken, and aborted.

### 2.2 The evidence

Four lines out of the 31 in `docs/conflict-evidence.txt`, with the session identifier shortened.
The file carries the `.txt` extension because `.gitignore` excludes `*.log`, and evidence that is not
committed is not evidence.
The columns are timestamp, session, statement number, thread, level, class, and message.

```
12:30:33.475,7dd861f3,0,3, DEBUG,StorageEngine,table=trips file=trips.csv rows=8 partitions=4 version=1
12:30:33.479,7dd861f3,0,36,DEBUG,StorageEngine,table=trips offset=232 column=city min=Copenhagen max=Copenhagen
12:30:33.501,7dd861f3,0,3, DEBUG,StorageEngine,table=trips file=trips.csv rows=8 partitions=4 version=2
12:30:33.502,7dd861f3,0,36,ERROR,TableVersions,conflict table=trips base=1 current=2
```

Line 1 is the setup on thread 3, which loads the table and makes it version 1. Line 2 is the loser at
work on thread 36: it has read the four partitions, found the single Esbjerg row in the last one, and
written that partition's one surviving row as a new partition at offset 232. It then parks. Line 3 is
the winner on thread 3, committing version 2. Line 4 is the loser waking up and failing, naming both
versions.

The thread column is what separates the two writers, and the session column shows they are the same
engine. One further detail is worth reading out of these lines. The loser's partition sits at offset
232 and is 30 bytes long, and the winner's first partition, three lines later in the full log, sits at
offset 262. The winner did not measure the file to find that address; it was handed 262 because the
loser had already reserved 232 to 261. The log therefore shows two writers appending to one file at
the same time and receiving ranges that do not overlap.

### 2.3 Outcome

The winner keeps version 2 and the table holds its 16 rows. The loser leaves the 30 bytes at offset
232 in the data file with no version pointing at them. They are invisible, because visibility comes
from the partition list alone, and they are wasted, which puts them in the same category as the dead
bytes of section 1.3. Both are found the same way: sort the newest version's partitions by offset,
compute each one's length, and every uncovered stretch of the file is dead or orphaned.

Rerunning the aborted statement on a fresh snapshot succeeds. It now sees both copies of the data, so
it deletes two Esbjerg rows instead of one and commits version 3. This is asserted by the test
`runsTheAbortedDeleteAgainOnTheVersionThatWon`. A clean failure is one that can simply be retried,
and it is clean here because nothing the loser did was half applied.

### 2.4 The strategy, and a better one

Our strategy is first committer wins, the simplest one available. Its cost is that it throws away work
that is usually still valid. A `COPY` only adds partitions and a `DELETE` only rewrites existing ones,
so two copies never touch the same partitions, and most `DELETE` and `COPY` pairs do not either. The
conflict above is a real abort of work that could have been kept.

The better strategy is to rebase instead of aborting. When the base version has moved, compare the
partitions the loser rewrote against those the winner replaced, using the offset as the name, since a
partition's number is a position in one version's list but its offset never changes. If the two sets
are disjoint, recommit the loser's partitions on top of the winner's version and retry the insert.
Only two `DELETE` statements that rewrite the same original partition remain a true conflict.

The gain is that `COPY` against `COPY` would never fail. The cost is an intersection test and a retry
loop, which is small, plus one consequence that is easy to miss: today a loser's bytes are orphaned,
but under rebasing they become reachable. An append that computed its offset by measuring the file
would then corrupt committed data rather than waste space, which is why the reservation described in
section 3.1 is a precondition for this feature rather than an optimisation.

## 3. Reflections

### 3.1 The storage layer

Concurrency changed the write path and left the read path alone. Before Part 2, an append measured
the file and wrote to the end of it:

```java
long base = fresh ? 0 : Files.size(file);
```

That is correct for one writer and wrong for two. Both can measure a file of 1000 bytes, both record
1000 as their partition's offset, and the second one to write silently takes bytes the first one
committed. Now a writer serializes one partition into memory, reserves the bytes with one
`getAndAdd` on an `AtomicLong` held per table, and writes them at the reserved offset with a
positional write. Offsets are correct by construction rather than by exclusion, and no lock exists
anywhere in the engine. A smaller change came with it: the data file is created with its header when
the table is created, which removed the special case for whichever writer happened to be first.

This came as a surprise twice, and the second time is the more useful lesson. The first surprise was
that the race existed at all, since the exercise text told us the race that mattered was in the
metadata. The second was that our first test for it proved nothing. We wrote a stress test that ran
four copies of one table on four threads, and it passed. To check that it could fail, we put the old
`Files.size` line back and ran the suite again. It stayed green. The threads spend their time parsing
CSV, so they almost never collide in the microsecond between measuring the file and writing to it.

The fix was a second hook, `beforeWrite`, that parks a writer between reserving bytes and filling
them. With it the race is reproducible on demand, and the same mutation now fails with the winner's
committed partition reading back as the other writer's rows. We would not have known the difference
without deliberately breaking the engine to see whether the tests noticed.

The third cost was one we did not predict at all, and it was not in the data. Running two writers
broke the log. `sessionId` and `statementNumber` come from the MDC, which is thread-local, so the
second thread wrote lines with both fields empty. The log is CSV read back by position, so an empty
`statementNumber` is not a gap in a line but a line the engine can no longer parse, and one such line
made the whole log unreadable to our own `COPY`:

```
error: conflict-evidence.log line 15: cannot parse '' as LONG for column statementNumber
```

We found this by dogfooding while producing the evidence for this report, not by a test, which is the
second time in this course that the MDC has broken the log in a way only reading the log revealed.
The engine now tags any thread that writes to it with its own session, and an integration test asserts
it.

### 3.2 ACID

Our language has no `BEGIN`, so one statement is one transaction over one table. That makes the
following honest rather than impressive.

**Atomicity: yes, for what is visible.** A commit is one map insert, so a statement either publishes
its whole partition list or none of it. The qualification matters: the bytes a failed statement wrote
stay in the data file. Atomicity holds over what a reader can reach, not over what the storage layer
contains.

**Consistency: only as type safety.** The binder checks that the table exists, that the columns exist,
and that a constant matches its column's type, and it does this before anything executes. There are no
keys, no uniqueness, no foreign keys, and no null constraints, so there is little else for a commit to
preserve. Consistency is cheap here because our schema promises so little.

**Isolation: the strongest of the four.** A reader pins a snapshot when it starts and reads it to the
end, so it sees no non-repeatable reads and no phantoms even while another statement commits. Writers
are serialized per table by the version key, so two concurrent writers of one table can never both
commit. Since a transaction is a single statement over a single table, every schedule the engine
accepts is equivalent to a serial one.

**Durability: absent.** The engine calls no `fsync` anywhere, and `catalog.json` is written only by
`close()`. A crash therefore loses every commit of the session, including ones that returned
successfully to the user. There is a second problem that is worse than losing the session: the catalog
is written in place rather than to a temporary file that is then renamed, so a crash during `close()`
can leave a truncated `catalog.json` and lose the *previous* session as well. Writing to a temporary
file and renaming it is atomic on POSIX, costs one line, and is the first thing we would change.

### 3.3 The retrofit

Versioning was added in Exercise 7 in one commit that touched 34 files and 1,106 lines. Seventeen of
those files are main sources. Roughly seven of them exist because the language gained `DELETE` and had
to carry it through the grammar, the AST, the printer, and the binder. The rest are versioning proper:
`Catalog` grew a version number, `StorageEngine` grew a commit, `Plan`, `Planner` and `ScanOperator`
grew a pinned snapshot, and `TableVersions`, `Snapshot`, `CopyStats` and `DeleteStats` are new.
Exercise 8 was much smaller, three main classes, because the commit had already been designed as one
atomic step. The engine grew from 28 main classes at the end of Part 1 to 34, and the test suite from
95 to 103.

The Part 1 decision that helped most was making partitions immutable. Copy-on-write was almost free
because nothing in the read path had to learn that data could change. The second was keeping the
statistics in the catalog rather than in a data file footer, which meant the rewrite set of a `DELETE`
is the same decision as the prune set of a `SELECT`, computed by one method that both call. We
expected to need two.

Two Part 1 decisions got in the way. Writing the catalog in place, and only at close, is why section
3.2 has nothing to say about durability. Putting every partition of a table in one growing file is
what created the append race, and a file per commit would have avoided it entirely.

The most intrusive change was not conceptual but mechanical: every read path had to take a `Snapshot`
parameter, because a reader must be told which version it reads rather than asking for the current
one. That is a signature change in `Planner`, `ScanOperator`, and half of `StorageEngine`.

Would designing versioning in from week 1 have been cheaper? We think the question points at the wrong
decision. The change that made the retrofit cheap was immutable partitions, and that was already
there in Part 1 for unrelated reasons. Adding a version counter early would have saved little. What
we would genuinely move earlier is the atomic catalog write, because it is not a feature that can be
retrofitted late without rethinking what a commit means.

### 3.4 AI usage

<!-- Rewrite this section in your own voice before submitting: the exercise asks for your reflection,
     not the assistant's. The facts below are what the repository records. -->

The use differed from Project 1 in one way that mattered. In Project 1, AI wrote first drafts of
classes and we reviewed them. In Part 2 the first use was as a design reviewer, before any code
existed: the three strategies we had for concurrent appends were written down, handed over with their
trade-offs, and rated, and the reply proposed a fourth that we had not considered, which is the offset
reservation now in the engine. That exchange is kept verbatim in
`docs/worries-going-from-ex7-to-ex8.txt`. Reviewing a design is a better use of the tool than
generating code, because a design review is cheap to check and a wrong suggestion costs nothing.

Where it misled us is recorded in section 3.1 and is worth repeating as a general point. The
assistant wrote a four-thread stress test and described it as evidence that the reservation was
correct. It was not, and the claim was only disproved by mutating the engine and watching the suite
stay green. A test that cannot fail is worse than no test, because it is counted as coverage. The
lesson we take into Part 3 is to mutate the code whenever a test claims to prove something about
concurrency.

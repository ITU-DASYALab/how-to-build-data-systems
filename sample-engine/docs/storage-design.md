# Storage Design

How to Build Data Systems, Fall 2026, Part 1.

This document records the storage decisions behind `dk.itu.datasys.storage` and the reasoning for
each. The engine keeps all persistent state under one data directory: a catalog file and one data
file per table.

```
<data directory>/
├── catalog.json      all metadata: schemas, partitions, min/max summaries
├── trips.dat         the rows of table trips, in the engine's binary format
└── logs.dat          the rows of table logs
```

Five classes carry the design. `Catalog` is the metadata tree and its JSON persistence, `DataFile`
is the binary format of a data file, `CsvReader` is the headerless CSV input, `Values` holds
everything that depends on a column type, and `StorageEngine` is the public API. That API writes with
`createTable` and `copyFile` and reads with `schema`, `partitionCount`, `columnRanges`, and
`readPartition`: the planner asks the catalog what a partition holds, and the scan asks for its rows.

## 1. Catalog storage

One catalog file for the whole engine, named `catalog.json`, in the root of the data directory. It
holds a single Java object tree that Jackson's `ObjectMapper` writes and reads.

One file rather than one per table, because the catalog is small and always read as a whole. A
single file also gives a single point of update, which is what Part 2 needs when a transaction has
to swap metadata atomically: writing one file is far closer to an atomic operation than updating
several.

JSON rather than a binary format of our own, because the catalog is metadata, not data. It is read
once per engine start and written once per DDL statement, so its encoding never appears in a hot
path. In exchange we get a file that is readable in an editor, diffable in a pull request, and
inspectable when a test fails. The trade-off is deliberate: the data files earn a hand-written
binary format because they are scanned, the catalog does not.

## 2. Catalog contents

The tree is three levels deep:

```java
record Catalog(List<Table> tables)
record Table(String name, List<ColumnSpec> columns, List<Partition> partitions)
record Partition(long offset, int rowCount, List<Summary> summaries)
record Summary(String min, String max)
```

A table knows its schema in column order and the partitions of its data file in the order they were
written. A partition knows where its rows begin in the data file, how many rows it has, and one
summary per column, again in column order.

The name of the data file is not stored: table `trips` lives in `trips.dat`. Part 1 allows one
`copyFile` per table, so a table has exactly one data file and a derived name is enough. Part 2,
where a second `COPY` appends, will add the file name to `Partition`, and partitions of the same
table will then point at different files. Nothing else about the structure changes.

Min and max are stored as text (`"12"`, `"23.5"`, `"Copenhagen"`) and parsed back with the same
`Values.parse` that reads CSV fields. This keeps the JSON readable and avoids a second value
representation. It is safe for the current types: `Double.toString` produces the shortest decimal
that parses back to the identical `double`, so a summary survives the round trip bit for bit. A type
whose text form does lose precision, `DECIMAL` for instance, would be the reason to revisit this.

## 3. Where the min/max summaries live

In the catalog only. The data files carry no statistics.

The argument is the one Snowflake and Iceberg make. Pruning is a decision taken before any data file
is opened, so the statistics it needs should not sit inside the files it is deciding about. With the
summaries in the catalog, a select that prunes every partition performs zero data-file I/O, and the
whole pruning path is exercised by tests that never touch a `RandomAccessFile`. A footer, Parquet's
choice, would be the natural answer for a writer that streams and cannot know a maximum until it has
seen the last value, but it forces the reader to open and seek in every file just to find out
whether it can skip it.

The price is real and worth naming: a data file is no longer self-describing. Read on its own,
`trips.dat` is a sequence of bytes whose schema and partition boundaries are unknown. Lose the
catalog and the data is lost with it, and a catalog that drifts out of step with the files is a
silent corruption rather than a loud one. The magic bytes and version in the file header are the
minimum defence, enough to detect that a file is not ours or not of our version, but not enough to
reconstruct it.

## 4. Restart

A fresh `StorageEngine` on an existing directory reads exactly one file: `catalog.json`. Its
constructor parses the JSON into the object tree above and holds it in memory for the rest of the
session. That single read is enough to answer a select, because the schema, the partition offsets,
and the summaries are all in it.

Data files are opened only when a partition actually has to be read, and closed again immediately.
The engine keeps no open file handles and no cached rows between calls.

## 5. Layout inside a partition

Row-wise. A partition is its rows back to back, and a row is its values in schema order.

Exercise 2 leaves the choice open, and we take the simpler one. The whole reader is `seek` to the
partition offset, then decode `rowCount` rows, which is a loop of about ten lines and has no notion
of column position. A columnar layout would let a select read only the predicate column instead of
whole rows, which is the real payoff of the format, but it requires a per-column offset in the
catalog and a two-pass writer, and it only pays off once queries project a subset of columns. Part 1
returns whole rows from every select, so the payoff would be zero today.

This is the decision most likely to be revisited. The catalog already records a byte offset per
partition, and turning that into a byte offset per column chunk is an additive change to
`Partition` plus a different loop in `DataFile`. Nothing above the storage layer would notice.

## 6. Partition size

1024 rows per partition by default, as `StorageEngine.DEFAULT_MAX_ROWS_PER_PARTITION`, overridable
through the constructor `StorageEngine(Path dataDirectory, int maxRowsPerPartition)`.

1024 is small enough that a partition of narrow rows stays well within a few tens of kilobytes, and
large enough that per-partition metadata stays negligible next to the data. The parameter matters
because it sets the granularity of pruning: fewer rows per partition means tighter min/max ranges
and more partitions skipped, at the cost of more catalog entries and more seeks. The tests use 2, so
that the eight-row golden file produces four partitions and pruning becomes observable on data small
enough to check by hand.

## 7. Value encodings and framing

A data file begins with an eight-byte header, then the rows of every partition, back to back:

| Bytes | Content |
|---|---|
| 0 to 3 | magic `DSYS` in ASCII |
| 4 to 7 | format version, currently 1, as a 4-byte int |
| 8 onwards | the rows of partition 0, then partition 1, and so on |

Values are encoded by type:

| Type | Encoding |
|---|---|
| `LONG` | 8-byte two's-complement long |
| `DOUBLE` | 8-byte IEEE 754 double |
| `STRING` | 4-byte length, then that many ASCII bytes |

Both numeric types are 64 bits wide. A single width for integers and a single width for
floating-point numbers means the format needs no widening rules and no per-value type tag, and it
covers everything the course loads, including timestamps in milliseconds and row counts that a
32-bit integer would overflow. The cost is eight bytes for a value like `distance = 12`, which a
compression or bit-packing step would recover; Part 1 has neither.

The header is what lets a reader reject a file that is not ours, or one written by a future version
of the format, instead of decoding nonsense. `DataFile.readHeader` runs on every partition read.

A reader finds a partition by seeking to the offset the catalog records for it, then decoding rows
sequentially. No length or count is framed in the file itself: the row count comes from the catalog
too. This follows from decision 3 and is the same trade, convenience in the reader paid for by a
file that cannot be read without its catalog.

The writer needs no seeking back. It streams into a `DataOutputStream` and takes each partition's
offset from `DataOutputStream.size()`, the count of bytes written so far, before writing the
partition's first row. Offsets are stored as `long` in the catalog, while `size()` is an `int` and
therefore stops being correct beyond 2 GB per data file. Course data is far below that; a file that
size would need a `CountingOutputStream` of our own.

## 8. Byte order

Big-endian, on all values, in all files.

The engine writes through `DataOutputStream` and reads through `RandomAccessFile`, both of which
implement the `DataOutput` and `DataInput` contracts. Those contracts specify big-endian, so writer
and reader agree by construction rather than by convention, and no call has to remember to set an
order. `ByteBuffer` would have given the same default but leaves the order settable per buffer,
which is exactly the kind of agreement that breaks silently.

The machines we run on are little-endian, so every integer and float is byte-swapped on the way in
and out. That cost is invisible next to the I/O around it, and we prefer a format whose byte order
is a documented property of the format over one that happens to match the machine that wrote it.

## Logging

Every log line names the class that wrote it, at no cost to the code: the logger is created per
class, and Log4j2's `%logger{1}` writes its simple name as the log's `className` column. Beyond the
per-call summary line, every statistic gets a line where it is created or used: one line per
min/max computed during `copyFile`, one line per prune-or-read decision taken in the planner. A
statistic that only exists in a Java object cannot be debugged after the fact.

`StorageEngine`'s constructor fills `sessionId` and `statementNumber` in the MDC if nothing has set
them yet, which is the case whenever the engine runs outside `Engine.main`, for instance under
JUnit. Without it those runs would write log lines with an empty `statementNumber`, and week 5's
`COPY` of the log file into a `LONG` column would fail to parse them.

## What Part 1 deliberately does not do

- One `COPY` per table. A second one throws `UnsupportedOperationException`; appending is Part 2.
- No deletes, no updates, no transactions. Data files are immutable once written, which is the
  property Part 2's transactions will build on.
- No concurrency control. One engine instance, one thread.
- The whole CSV is read into memory before it is written out in partitions. Streaming it would be a
  small change in `copyFile` and is what a file larger than memory would require.

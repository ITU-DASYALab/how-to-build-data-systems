# How to Build Data Systems

Course material of How to Build Data Systems, a master's course at the IT University of Copenhagen. Over 12 lectures, 12 exercises, and 3 projects, students build a small OLAP database engine in Java and learn the engineering process behind it: design records, code review, testing, benchmarking, and dogfooding, where the engine analyzes its own log.

| Folder | Content |
|--------|---------|
| `lectures/` | Slides of the 12 lectures (PowerPoint and PDF) and the lecture outline (`LectureOutline.md`) |
| `exercises/` | The 12 weekly exercise sheets (Markdown and PDF) and `make-pdfs.sh`, which renders the exercise and project sheets to PDF |
| `projects/` | The 3 project descriptions (Markdown and PDF) |
| `sample-engine/` | The reference engine and its design records and project reports (`docs/`) |
| `survey/` | Anonymous student surveys of the Fall 2026 run |

## The Three Projects

1. **Store, copy, select:** `CREATE TABLE`, `COPY` from CSV into the engine's own binary format with partitions and min/max statistics, and `SELECT` with partition pruning.
2. **Deletes and light-weight transactions:** copy-on-write `DELETE`, repeated `COPY`, and a versioned catalog where the first committer wins.
3. **Joins and plan rearrangement:** multi-table hash joins and a join order chosen from statistics.

Every SQL statement the engine supports runs unchanged in DuckDB, which serves as the reference for differential testing.

## Building the Sample Engine

Requires Java 25 and Maven 3.9.

```
git clone https://github.com/ITU-DASYALab/how-to-build-data-systems.git
cd how-to-build-data-systems/sample-engine
mvn package
./engine -c "create table trips(city string, distance long, price double)"
./engine -c "copy trips from 'src/test/resources/trips.csv'"
./engine -c "select * from trips where distance > 100"
```

`sample-engine/sample-commands.txt` walks through all three projects and the dogfooding of the engine's log.

## License

Copyright (c) 2026 Martin Hentschel and IT University of Copenhagen.

The course material (`lectures/`, `exercises/`, `projects/`, `survey/`) is licensed under [Creative Commons Attribution 4.0 International (CC BY 4.0)](LICENSE). The sample engine (`sample-engine/`) is licensed under the [MIT License](sample-engine/LICENSE).

Third-party material in the slides, such as photos, figures from papers, screenshots, and logos, is not covered by these licenses. It keeps the license of its source, which is named on the slide where it appears.

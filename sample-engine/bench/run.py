#!/usr/bin/env python3
"""Runs the experiment of docs/project1-report.md and writes the measurements.

For every generated CSV file, both engines load the table into a fresh database and then run the
two statements five times each, in one session. The runtimes come from each engine's own
instrumentation: ours from the `durationMs` of the executor's summary line in logs/engine.log,
DuckDB's from its `.timer on` lines. Rows go to a file, so no terminal I/O is measured.

The working directory holds the generated CSV files, both engines' databases, the log, and the
results. Keep it on a Linux-native filesystem: under WSL2 a directory below /mnt/c costs a
Windows syscall per flush, which is more than either engine spends on the query. The log of every
point of the sweep is kept, since it is the evidence behind every number in the report.

Usage: BENCH_WORK=<directory> bench/run.py [size ...]     (default: all five sizes)
"""
import os
import re
import shutil
import subprocess
import sys
import time
from pathlib import Path

SIZES = ["1kB", "100kB", "1MB", "10MB", "100MB"]
REPEATS = 5
SCHEMA = "CREATE TABLE trips (city STRING, distance LONG, price DOUBLE);"
QUERIES = {"Q1": "SELECT * FROM trips WHERE city = 'Copenhagen';",
           "Q2": "SELECT * FROM trips WHERE price = 1000000.0;"}
HEAP = "-Xmx4g"
TIMEOUT_S = 600

REPO = Path(__file__).resolve().parent.parent
WORK = Path(os.environ.get("BENCH_WORK", REPO)).resolve()
CSV = WORK / "csv"
RESULTS = WORK / "results"
LOGS = Path("logs")


def script_lines(size):
    """The 12 statements of one measurement session: create, copy, then five of each query."""
    return [SCHEMA, f"COPY trips FROM '{CSV}/trips_{size}.csv';"] \
        + [QUERIES["Q1"]] * REPEATS + [QUERIES["Q2"]] * REPEATS


def run_ours(size):
    """Our engine on a fresh data directory. Returns load and query runtimes in milliseconds."""
    shutil.rmtree("data", ignore_errors=True)
    script = RESULTS / f"ours_{size}.sql"
    script.write_text("\n".join(script_lines(size)) + "\n")

    start = time.monotonic()
    with open(RESULTS / f"ours_{size}_rows.csv", "w") as rows:
        subprocess.run([str(REPO / "engine"), "-f", str(script)], stdout=rows,
                       stderr=subprocess.DEVNULL, check=True, timeout=TIMEOUT_S,
                       env={**os.environ, "ENGINE_JAVA_OPTS": HEAP})
    wall = time.monotonic() - start

    durations = our_durations(size)
    return measurements(durations[1], durations[2:], wall)


def our_durations(size):
    """The twelve statement runtimes of this size's session, out of the engine's own log.

    The log holds every session of the sweep and rotates at 10 MB, so neither a file nor a byte
    offset identifies a run. The `sql=` line of the COPY names the file that was loaded, which
    gives the session, and the session gives its statements, in statementNumber order.
    """
    lines = [line.split(",", 6) for path in LOGS.glob("engine*.log")
             for line in path.read_text().splitlines()]
    copied = [fields for fields in lines
              if fields[-1].startswith("sql=COPY") and f"trips_{size}.csv'" in fields[-1]]
    session = copied[-1][1]
    statements = sorted((fields for fields in lines
                         if fields[1] == session and fields[-1].startswith("statement=")),
                        key=lambda fields: int(fields[2]))
    return [int(re.search(r"durationMs=(\d+)", fields[-1]).group(1)) for fields in statements]


def run_duckdb(size):
    """DuckDB on a fresh database file, driven by the same twelve statements."""
    database = RESULTS / f"duck_{size}.db"
    for path in (database, Path(f"{database}.wal")):
        path.unlink(missing_ok=True)
    script = "\n".join([".timer on", SCHEMA, f"COPY trips FROM '{CSV}/trips_{size}.csv';",
                        f".output {RESULTS}/duckdb_{size}_rows.csv"]
                       + [QUERIES["Q1"]] * REPEATS + [QUERIES["Q2"]] * REPEATS) + "\n"

    start = time.monotonic()
    done = subprocess.run(["duckdb", "-csv", "-noheader", str(database)], input=script,
                          capture_output=True, text=True, check=True, timeout=TIMEOUT_S)
    wall = time.monotonic() - start

    seconds = [float(s) for s in re.findall(r"Run Time \(s\): real ([0-9.]+)", done.stdout)]
    durations = [round(s * 1000) for s in seconds]
    return measurements(durations[1], durations[2:], wall)


def measurements(load_ms, query_ms, wall_seconds):
    """Splits the ten query runtimes into the two statements and keeps the load next to them."""
    return {"load_ms": load_ms, "wall_s": round(wall_seconds, 1),
            "Q1": query_ms[:REPEATS], "Q2": query_ms[REPEATS:]}


def file_facts(size):
    path = CSV / f"trips_{size}.csv"
    return path.stat().st_size, sum(1 for _ in path.open())


def main():
    sizes = sys.argv[1:] or SIZES
    RESULTS.mkdir(parents=True, exist_ok=True)
    os.chdir(WORK)
    measured = RESULTS / "measurements.csv"
    rows = measured.read_text().splitlines() if measured.exists() \
        else ["engine,size,bytes,rows,statement,run,duration_ms"]
    for size in sizes:
        size_bytes, row_count = file_facts(size)
        for engine, run in (("ours", run_ours), ("duckdb", run_duckdb)):
            try:
                result = run(size)
            except (subprocess.SubprocessError, IndexError) as failure:
                # A point that runs out of heap or out of time is a result, not a reason to stop
                print(f"{engine:7} {size:6} FAILED: {type(failure).__name__}", flush=True)
                continue
            print(f"{engine:7} {size:6} load={result['load_ms']}ms wall={result['wall_s']}s "
                  f"Q1={result['Q1']} Q2={result['Q2']}", flush=True)
            for statement in ("load", "Q1", "Q2"):
                times = [result["load_ms"]] if statement == "load" else result[statement]
                for run_number, duration in enumerate(times, start=1):
                    rows.append(f"{engine},{size},{size_bytes},{row_count},"
                                f"{statement},{run_number},{duration}")
            measured.write_text("\n".join(rows) + "\n")
    print(f"\nwrote {measured}, {len(rows) - 1} measurements")


if __name__ == "__main__":
    main()

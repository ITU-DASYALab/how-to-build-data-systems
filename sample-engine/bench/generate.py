#!/usr/bin/env python3
"""Writes the trips CSV files of the experiment in docs/project1-report.md.

One row is city,distance,price. The city is drawn uniformly from the six cities of the course
data, the distance at random, and the price is an ascending sequence centred on 1,000,000, so
that the file starts below that value, ends above it, and exactly one row matches
`price = 1000000.0` at every size. The seed is fixed, so the files are the same on every machine.

Usage: bench/generate.py [output directory]
"""
import random
import sys
from pathlib import Path

CITIES = ["Aalborg", "Aarhus", "Copenhagen", "Esbjerg", "Odense", "Roskilde"]
SIZES = {"1kB": 1_000, "100kB": 100_000, "1MB": 1_000_000, "10MB": 10_000_000, "100MB": 100_000_000}
SEED = 20260804
CENTRE = 1_000_000


def build(row_count):
    """The whole file as one string: same seed, same rows, on every run."""
    rng = random.Random(SEED)
    first_price = CENTRE - row_count // 2
    return "".join(
        f"{rng.choice(CITIES)},{rng.randrange(1, 1000)},{first_price + i}.0\n"
        for i in range(row_count)
    )


def generate(path, target_bytes):
    """Writes a file of about target_bytes, returning its row count and its actual size."""
    row_count = max(1, target_bytes // 24)
    text = build(row_count)
    for _ in range(3):
        if abs(len(text) - target_bytes) <= target_bytes // 200:
            break
        row_count = max(1, round(row_count * target_bytes / len(text)))
        text = build(row_count)
    path.write_text(text, encoding="ascii")
    return row_count, len(text)


def main():
    directory = Path(sys.argv[1] if len(sys.argv) > 1 else "bench/data")
    directory.mkdir(parents=True, exist_ok=True)
    for name, target in SIZES.items():
        rows, size = generate(directory / f"trips_{name}.csv", target)
        print(f"trips_{name}.csv rows={rows} bytes={size}")


if __name__ == "__main__":
    main()

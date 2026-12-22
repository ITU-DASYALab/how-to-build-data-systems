#!/usr/bin/env python3
"""Writes the CSV files of the join-order benchmark in docs/project3-report.md.

Two fact tables that share one foreign key, and the dimension they share:

    customers (c_custkey, c_name, c_city)          1,000 rows over 100 cities, 10 per city
    orders    (o_orderkey, o_custkey, o_quantity)  100,000 rows, exactly 100 per customer
    shipments (s_shipkey, s_custkey, s_weight)     100,000 rows, exactly 100 per customer

The shape is what makes join order matter. Joining the two fact tables first pairs every order of a
customer with every shipment of that customer, which is 1,000 x 100 x 100 = 10,000,000 rows. Joining
the filtered dimension first leaves 10 x 100 = 1,000 rows. A star schema cannot show this, because a
dimension key is unique and the first join can then never produce more rows than the fact table.

Two properties are exact rather than random, so that the selectivity is a stated number rather than
a measured one. Cities are assigned round-robin, so every city holds exactly 10 customers and the
filter keeps exactly 1%. Each customer gets exactly 100 rows in each fact table. The foreign keys
are then shuffled, so that no partition holds a narrow range of customer keys: that keeps the NDV of
a partition close to the NDV of the table and the estimates honest. The seed is fixed, so the files
are the same on every machine.

Usage: bench/join_generate.py [output directory]
"""
import random
import sys
from pathlib import Path

CUSTOMERS = 1_000
CITIES = 100
ROWS_PER_CUSTOMER = 100
SEED = 20260807

#: The city the benchmark filters on, and the customers it keeps.
FILTER_CITY = "city042"
FILTERED_CUSTOMERS = CUSTOMERS // CITIES


def write_customers(path):
    """One customer per row, cities round-robin so every city holds the same number of them."""
    path.write_text("".join(
        f"{key},name{key},city{key % CITIES:03d}\n" for key in range(1, CUSTOMERS + 1)
    ), encoding="ascii")


def write_facts(path, seed, value):
    """One fact table: exactly ROWS_PER_CUSTOMER rows per customer, in shuffled key order."""
    rng = random.Random(seed)
    keys = [customer for customer in range(1, CUSTOMERS + 1) for _ in range(ROWS_PER_CUSTOMER)]
    rng.shuffle(keys)
    path.write_text("".join(
        f"{row},{key},{value(rng)}\n" for row, key in enumerate(keys, start=1)
    ), encoding="ascii")


def main():
    directory = Path(sys.argv[1] if len(sys.argv) > 1 else "bench/data")
    directory.mkdir(parents=True, exist_ok=True)

    write_customers(directory / "customers.csv")
    write_facts(directory / "orders.csv", SEED + 1, lambda rng: rng.randrange(1, 10))
    write_facts(directory / "shipments.csv", SEED + 2, lambda rng: rng.randrange(100, 10000) / 100)

    for name in ("customers", "orders", "shipments"):
        path = directory / f"{name}.csv"
        print(f"{name}.csv rows={sum(1 for _ in path.open())} bytes={path.stat().st_size}")


if __name__ == "__main__":
    main()

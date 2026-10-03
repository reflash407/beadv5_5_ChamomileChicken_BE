#!/usr/bin/env python3
"""Compare Job 1 boundary planners without running the calculation batch."""

import argparse
from datetime import datetime, timezone
import os
from pathlib import Path
import re
import subprocess
from tempfile import TemporaryDirectory
from uuid import uuid4
from zipfile import ZipFile

from settlement_benchmark_job1 import Benchmark, SCRIPTS, make_plans, save_json
from settlement_benchmark_report import compare_snapshots, write_csv
from settlement_benchmark_seed import ROOT, add_distribution_arguments


STRATEGIES = ("exact", "hourly")
PROBE_CLASS = "jabaclass.settlement.infrastructure.batch.partition.SettlementJob1PlanningProbe"
HOURLY_PROBE_SOURCES = ("SettlementHourlyCalculationPartitionPlanner.java",
                        "SettlementHourlyPartitionBoundarySelector.java", "SettlementHourlyPlanningQueries.java")
PREPARE_MONTH = """
INSERT INTO settlements (
    id, seller_id, settlement_month, original_amount, fee_amount, fee_rate,
    settlement_amount, calculation_count, status, created_at, updated_at
)
SELECT md5('planning-benchmark:' || seller_id || ':' || :'month')::uuid,
       seller_id, :'month', 0, 0, 0, 0, 0, 'PREPARING', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP
FROM (SELECT DISTINCT seller_id FROM settlement_targets WHERE settlement_month = :'month') AS sellers;
ANALYZE settlements;
"""


def compile_probe(benchmark, directory, log):
    jar = ROOT / "service/settlement/batch/build/libs/settlement-batch-benchmark.jar"
    with ZipFile(jar) as archive:
        members = [name for name in archive.namelist() if name.startswith(("BOOT-INF/classes/", "BOOT-INF/lib/"))]
        archive.extractall(directory, members)
    classpath = os.pathsep.join((str(directory), str(directory / "BOOT-INF/classes"), str(directory / "BOOT-INF/lib/*")))
    experiment_sources = ROOT / "service/settlement/batch/src/test/java/jabaclass/settlement/infrastructure/batch/partition"
    benchmark.run(["javac", "-cp", classpath, "-d", str(directory), str(SCRIPTS / "SettlementJob1PlanningProbe.java"),
                   *(str(experiment_sources / name) for name in HOURLY_PROBE_SOURCES)], log=log)
    return classpath


def measure(benchmark, directory, classpath, plan, args, strategy):
    benchmark.reset_postgres_for_measurement(directory, cooldown_seconds=args.cooldown_seconds)
    before = benchmark.read_sql("settlement_benchmark_snapshot.sql")
    address = benchmark.run([*benchmark.compose, "port", "settlement-db", "5432"])
    if not re.fullmatch(r"127\.0\.0\.1:[1-9]\d*", address):
        raise ValueError(f"Expected a loopback database endpoint, got {address!r}.")
    log_path = directory / "planner.log"
    month = plan["target_month"][:7]
    benchmark.run(["java", "-Duser.timezone=Asia/Seoul", "-cp", classpath, PROBE_CLASS, address, month,
                   benchmark.job1_input_cutoff.isoformat(), str(args.rows_per_partition), strategy],
                  log=log_path, timeout=args.timeout)
    after = benchmark.read_sql("settlement_benchmark_snapshot.sql")
    result, statements = compare_snapshots(before, after)
    write_csv(directory / "statement_deltas.csv", statements)

    log = log_path.read_text(encoding="utf-8")
    match = re.search(r"^\[JOB1_PLANNING_RESULT\] (\d+) (\d+) (\d+\.\d+)$", log, re.MULTILINE)
    if not match or int(match[1]) != plan["payments_per_month"]:
        raise ValueError(f"Planning probe did not see the expected payment candidates. See {log_path}.")
    decision = re.search(r"boundary selection\. type=PAYMENT mode=(\S+) reason=(\S+)", log)
    all_sql = result["sql_by_category"]
    return {
        "payments": int(match[1]), "partitions": int(match[2]), "planning_elapsed_ms": float(match[3]),
        "count_sql_ms": round(all_sql.get("partition_count", {}).get("exec_ms", 0), 3),
        "group_by_hour_sql_ms": round(all_sql.get("partition_hourly_count", {}).get("exec_ms", 0), 3),
        "boundary_sql_ms": round(all_sql.get("partition_boundary", {}).get("exec_ms", 0), 3),
        "boundary_mode": decision[1] if decision else strategy, "boundary_reason": decision[2] if decision else "",
    }


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--month", default="26-06")
    parser.add_argument("--rows", type=int, nargs="+", default=[2_000_000])
    parser.add_argument("--previous-rows", type=int, default=125_000)
    parser.add_argument("--rows-per-partition", type=int, default=1_000_000)
    parser.add_argument("--repeat", type=int, default=2)
    parser.add_argument("--timeout", type=int, default=21_600)
    parser.add_argument("--cooldown-seconds", type=int, default=0)
    parser.add_argument("--output", type=Path, default=ROOT / "build/settlement-benchmark/job1-planning")
    parser.add_argument("--dry-run", action="store_true")
    add_distribution_arguments(parser)
    args = parser.parse_args()
    args.chunk_size = 1000
    if args.rows_per_partition < 1 or args.cooldown_seconds < 0:
        parser.error("--rows-per-partition must be positive and --cooldown-seconds non-negative.")
    try:
        plans = make_plans(args)
    except (ValueError, OverflowError) as error:
        parser.error(str(error))
    if any(plan["payments_per_month"] <= args.rows_per_partition for plan in plans):
        parser.error("Each size must have more payments than --rows-per-partition to exercise boundary selection.")
    orders = [STRATEGIES if number % 2 == 0 else STRATEGIES[::-1] for number in range(args.repeat)]
    manifest = {"plans": plans, "order": orders, "rows_per_partition": args.rows_per_partition,
                "index_layout": "consolidated", "target_type": "PAYMENT"}
    if args.dry_run:
        for plan in plans:
            print(f"{plan['payments_per_month']:,} payments; order={orders}")
        return 0

    suite_id = uuid4().hex[:12]
    run_name = f"{datetime.now(timezone.utc):%Y%m%dT%H%M%SZ}-{suite_id}"
    directory = args.output.resolve() / run_name
    directory.mkdir(parents=True)
    benchmark = Benchmark(f"jabaclass-benchmark-planning-{suite_id}", args.chunk_size, args.timeout)
    csv_path = directory / "planning-comparison.csv"
    print(f"Results: {directory}", flush=True)
    save_json(directory / "manifest.json", manifest)
    results = []
    current = directory
    try:
        with TemporaryDirectory(prefix="job1-planning-probe-") as temporary:
            benchmark.run(["./gradlew", ":service:settlement:benchmarkBootJar"], log=directory / "gradle-build.log")
            classpath = compile_probe(benchmark, Path(temporary), directory / "javac.log")
            benchmark.run([*benchmark.compose, "build", "settlement"], log=directory / "docker-build.log")

            for size_number, (rows, plan) in enumerate(zip(args.rows, plans), 1):
                size_directory = directory / f"{size_number:03d}-{rows}"
                size_directory.mkdir()
                current = size_directory
                benchmark.prepare_database(plan, current, index_layout="consolidated", target_fillfactor=None)
                benchmark.sql(PREPARE_MONTH, month=plan["target_month"][:7])
                for repetition, order in enumerate(orders, 1):
                    for strategy in order:
                        current = size_directory / f"{repetition:02d}-{strategy}"
                        current.mkdir()
                        print(f"{rows:,} targets, {strategy}, repetition {repetition}/{args.repeat}", flush=True)
                        measured = measure(benchmark, current, classpath, plan, args, strategy)
                        results.append({"target_rows": rows, "round": repetition, "strategy": strategy, **measured})
                        write_csv(csv_path, results)
                benchmark.cleanup(current, keep_db=False, remove_images=size_number == len(plans))
    except (OSError, ValueError, RuntimeError, subprocess.SubprocessError, KeyboardInterrupt) as error:
        print(f"Stopped: {error}. See {current}", flush=True)
        benchmark.save_failure_logs(current)
        try:
            benchmark.cleanup(current, keep_db=False, remove_images=True)
        except (OSError, RuntimeError, subprocess.SubprocessError) as cleanup_error:
            print(f"Could not finish Docker cleanup for {benchmark.project}: {cleanup_error}", flush=True)
        return 1
    print(f"Report: {csv_path}", flush=True)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())

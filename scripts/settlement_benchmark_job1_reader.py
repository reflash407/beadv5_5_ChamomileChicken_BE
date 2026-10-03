#!/usr/bin/env python3
"""Compare the status and ingestion-window Job 1 implementations on identical input."""

import argparse
from datetime import datetime, timezone
import json
from pathlib import Path
import subprocess
from time import monotonic
from uuid import uuid4
from zoneinfo import ZoneInfo

from settlement_benchmark_job1 import Benchmark, expected_counts, file_sha256, make_plans, save_json
from settlement_benchmark_report import run_metrics, write_csv
from settlement_benchmark_seed import ROOT, add_distribution_arguments


MODES = ("single", "time")
LABELS = {"single": "status", "time": "time-window"}
SQL_FIELDS = ("calls", "total_exec_time", "shared_blks_hit", "shared_blks_read",
              "temp_blks_read", "temp_blks_written", "blk_read_time", "wal_bytes")
SQL_GROUPS = ("cursor_read", "settlement_preparation_read", "existing_calculation",
              "target_update", "calculation_insert")
TIME_INDEXES = """
    BEGIN;
    DROP INDEX public.idx_settlement_targets_pending_cursor;
    CREATE INDEX idx_settlement_targets_created_cursor
        ON public.settlement_targets (target_type, created_at, id)
        WHERE calculation_status <> 'INVALID';
    CREATE INDEX idx_settlement_targets_held_cursor
        ON public.settlement_targets (target_type, created_at, id)
        WHERE calculation_status = 'ON_HOLD';
    ANALYZE public.settlement_targets;
    COMMIT;
"""


def prepare_template(benchmark, plan, directory):
    benchmark.prepare_database(plan, directory, index_layout="consolidated", target_fillfactor=None)
    # The seeder can stamp current and historical rows with the same transaction time.
    # Move only historical arrivals outside the input window, identically for both variants.
    lower_bound = benchmark.sql("""
        SELECT to_char(min(created_at), 'YYYY-MM-DD"T"HH24:MI:SS.US')
        FROM public.settlement_targets
        WHERE settlement_month = :'month';
        """, month=plan["target_month"][:7])
    created_from = datetime.fromisoformat(lower_bound).replace(tzinfo=ZoneInfo("Asia/Seoul"))
    benchmark.sql("""
        UPDATE public.settlement_targets
        SET created_at = :'created_from'::timestamp - INTERVAL '1 day'
        WHERE settlement_month = :'previous_month'
          AND created_at >= :'created_from'::timestamp;
        VACUUM (ANALYZE) public.settlement_targets;
        """, created_from=lower_bound, previous_month=plan["previous_month"][:7])
    benchmark.freeze_comparison_database()
    created_from = created_from.astimezone(timezone.utc)
    save_json(directory / "ingestion-window.json", {
        "created_from_inclusive": created_from.isoformat(),
        "created_until_exclusive": benchmark.job1_input_cutoff.isoformat(),
    })
    return created_from


def run_variant(benchmark, plan, directory, mode, repetition, created_from, cooldown_seconds):
    benchmark.restore_comparison_database(directory, index_layout="current")
    if mode == "time":
        timing_path = directory / "preparation-timing.json"
        preparation = json.loads(timing_path.read_text(encoding="utf-8"))
        started = monotonic()
        benchmark.sql(TIME_INDEXES)
        preparation["index_setup_ms"] = round((monotonic() - started) * 1000)
        save_json(timing_path, preparation)
    result, statements = benchmark.collect(
        plan, directory, mode=mode, created_from=created_from, verify_details=False,
        cooldown_seconds=cooldown_seconds,
    )
    save_json(directory / "metrics.json", result)
    write_csv(directory / "statement-deltas.csv", statements)
    rows = sum(expected_counts(plan).values())
    measurements = run_metrics({**result, "rows": rows, "repetition": repetition, "directory": directory.name})
    for group in SQL_GROUPS:
        matches = [statement for statement in statements if statement["category"] == group]
        for field in SQL_FIELDS:
            measurements[f"{group}_{field}"] = round(sum(statement[field] for statement in matches), 3)
    return {"mode": LABELS[mode], **measurements}


def compare_pair(runs, first_mode):
    status, time_window = (runs[mode] for mode in MODES)
    pair = {"rows": status["rows"], "repetition": status["repetition"], "first": LABELS[first_mode]}
    for metric in ("elapsed_ms", "process_ms", "preparation_elapsedMs", "payment_elapsedMs", "refund_elapsedMs",
                   "cursor_read_total_exec_time", "existing_calculation_total_exec_time",
                   "target_update_total_exec_time", "calculation_insert_total_exec_time",
                   "target_updates", "calculation_inserts", "wal_bytes", "checkpoints_req"):
        before, after = status[metric], time_window[metric]
        pair[f"status_{metric}"] = before
        pair[f"time_{metric}"] = after
        pair[f"time_minus_status_{metric}"] = round(after - before, 3)
    pair["elapsed_reduction_pct"] = round(100 * (1 - time_window["elapsed_ms"] / status["elapsed_ms"]), 2)
    return pair


def measure(benchmark, directory, args, plans, orders):
    benchmark.run(["./gradlew", ":service:settlement:benchmarkBootJar"], log=directory / "gradle-build.log")
    benchmark.run([*benchmark.compose, "--profile", "batch", "build", "settlement", "settlement-batch"],
                  log=directory / "docker-build.log")
    manifest = json.loads((directory / "manifest.json").read_text(encoding="utf-8"))
    manifest["docker_vm_arch_cpus_mem_bytes"] = benchmark.run(
        ["docker", "info", "--format", "{{.Architecture}} {{.NCPU}} {{.MemTotal}}"])
    manifest["jar_sha256"] = {
        module: file_sha256(ROOT / f"service/settlement/{module}/build/libs/settlement-{module}-benchmark.jar")
        for module in ("api", "batch")
    }
    save_json(directory / "manifest.json", manifest)
    runs, comparisons = [], []
    for number, plan in enumerate(plans, start=1):
        prep = directory / f"prepare-{number:02d}"
        prep.mkdir()
        created_from = prepare_template(benchmark, plan, prep)
        rows = sum(expected_counts(plan).values())
        for repetition, order in enumerate(orders, start=1):
            pair = {}
            for mode in order:
                run = directory / f"{number:02d}-r{repetition:02d}-{LABELS[mode]}"
                run.mkdir()
                print(f"{rows:,} targets, {LABELS[mode]}, repetition {repetition}/{args.repeat}", flush=True)
                pair[mode] = run_variant(benchmark, plan, run, mode, repetition, created_from, args.cooldown_seconds)
                runs.append(pair[mode])
                write_csv(directory / "runs.csv", runs)
            comparisons.append(compare_pair(pair, order[0]))
            write_csv(directory / "comparison.csv", comparisons)
        if number < len(plans):
            benchmark.cleanup(prep, keep_db=False, remove_images=False)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--month", default="26-06")
    parser.add_argument("--rows", type=int, nargs="+", default=[1_500_000])
    parser.add_argument("--previous-rows", type=int, default=125_000)
    parser.add_argument("--repeat", type=int, default=2, help="Number of pairs at each input size.")
    parser.add_argument("--chunk-size", type=int, default=1000)
    parser.add_argument("--max-wal-size-gib", type=int, default=4)
    parser.add_argument("--cooldown-seconds", type=int, default=0)
    parser.add_argument("--timeout", type=int, default=7200)
    parser.add_argument("--output", type=Path, default=ROOT / "build/settlement-benchmark/job1-reader")
    parser.add_argument("--dry-run", action="store_true")
    add_distribution_arguments(parser)
    args = parser.parse_args()
    if args.max_wal_size_gib < 1 or args.cooldown_seconds < 0:
        parser.error("max_wal_size must be positive and cooldown must be non-negative.")
    try:
        plans = make_plans(args)
    except (ValueError, OverflowError) as error:
        parser.error(str(error))
    orders = [MODES if repetition % 2 == 0 else MODES[::-1] for repetition in range(args.repeat)]
    manifest = {
        "plans": plans, "run_order": [[LABELS[mode] for mode in order] for order in orders],
        "chunk_size": args.chunk_size, "max_wal_size_gib": args.max_wal_size_gib,
        "cooldown_seconds": args.cooldown_seconds, "timeout_seconds": args.timeout,
        "database_preparation": "same_seed_template; checkpoint_and_restart_per_run",
        "status_target_index": "idx_settlement_targets_pending_cursor",
        "time_target_indexes": ["idx_settlement_targets_created_cursor", "idx_settlement_targets_held_cursor"],
    }
    if args.dry_run:
        print(json.dumps(manifest, indent=2))
        return 0

    suite_id = uuid4().hex[:12]
    project = f"jabaclass-benchmark-job1-reader-{suite_id}"
    directory = args.output.resolve() / f"{datetime.now(timezone.utc):%Y%m%dT%H%M%SZ}-{suite_id}"
    directory.mkdir(parents=True)
    save_json(directory / "manifest.json", {**manifest, "project": project})
    print(f"Results: {directory}\nDocker project: {project}", flush=True)
    benchmark = Benchmark(project, args.chunk_size, args.timeout, max_wal_size_gib=args.max_wal_size_gib)
    failed = False
    try:
        measure(benchmark, directory, args, plans, orders)
    except (OSError, KeyError, RuntimeError, ValueError, subprocess.SubprocessError, KeyboardInterrupt) as error:
        (directory / "error.txt").write_text(f"{type(error).__name__}: {error}\n", encoding="utf-8")
        benchmark.save_failure_logs(directory)
        print(f"Stopped. {type(error).__name__}: {error}. See {directory / 'error.txt'}.", flush=True)
        failed = True
    finally:
        try:
            benchmark.cleanup(directory, keep_db=False, remove_images=True)
        except (OSError, RuntimeError, subprocess.SubprocessError) as error:
            print(f"Could not finish Docker cleanup for {project}: {error}", flush=True)
            failed = True
    if failed:
        return 1
    print(f"Report: {directory / 'comparison.csv'}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())

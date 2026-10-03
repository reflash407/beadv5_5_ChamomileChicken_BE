#!/usr/bin/env python3
"""Measure PostgreSQL or Redis settlement aggregation on isolated databases."""

import argparse
from contextlib import nullcontext
from datetime import datetime, timezone
import json
from math import ceil
from pathlib import Path
import re
from statistics import median
import subprocess
import time
from uuid import uuid4

from settlement_benchmark_job1 import Benchmark, expected_counts, save_json
from settlement_benchmark_report import (
    STATEMENT_FIELDS, compare_snapshots, statement_category, summarize_logs, write_csv,
)
from settlement_benchmark_seed import ROOT, add_distribution_arguments, build_plan
from settlement_job2_seed import defer_seed_indexes, report_seed_progress


AGGREGATION_STEP = "settlementAggregationStep"
REDIS_AGGREGATION_STEP = "settlementRedisAggregationStep"
REDIS_PERSISTENCE_STEP = "settlementRedisPersistenceStep"
REDIS_CALCULATION_CHUNK_SIZE = 1000
REDIS_PERSISTENCE_CHUNK_SIZE = 500
DEFAULT_LAYOUT_COMPARISON_REDIS_DELAY_MS = 1
DEFAULT_SUM_COMPARISON_CHUNK_SIZE = 3000
SUM_COMPARISON_PROFILE = "benchmark-job2-sum-groups"
REDIS_LAYOUTS = ("lua-hash-scan", "bitfield-scan", "bitfield-range")
REDIS_COMMANDS = ("eval", "evalsha", "exists", "hincrby", "zadd", "zscore", "zrangebylex", "hmget",
                  "hget", "hset", "hscan", "bitfield", "bitfield_ro", "setrange", "getrange")
SNAPSHOT = "settlement_benchmark_snapshot.sql"
DEFAULT_SELLERS = (10_000, 50_000, 100_000)
QUERY_PREFIXES = {
    "settlement_id_reader": "select s.id from settlements s where",
    "settlement_sum": "select c.settlement_id, sum(",
    "redis_calculation_reader": "select c.settlement_id, c.settlement_base_amount,",
    "fee_statement_insert": "insert into settlement_fee_statements",
    "settlement_update": "update settlements set original_amount",
    "historical_grade_sum": "select seller_id,sum(original_amount)",
}


def classify_query(query):
    normalized = " ".join(query.lower().split())
    if re.search(r"\bsettlement_targets\b", normalized):
        return "source_target"
    for category, prefix in QUERY_PREFIXES.items():
        if normalized.startswith(prefix):
            return category
    return statement_category(query)


def log_steps(directory, artifact, run_id):
    lines = (directory / f"{artifact}.log").read_text(encoding="utf-8").splitlines()
    steps = summarize_logs(line for line in lines if f"runId={run_id} " in line)
    save_json(directory / f"{artifact}-steps.json", steps)
    return steps


def check_steps(steps, items, chunks, aggregation_step):
    aggregation = steps[aggregation_step]
    if aggregation["status"] != "COMPLETED" or aggregation["rollbacks"]:
        raise ValueError(f"{aggregation_step} did not complete without rollbacks. See job2-steps.json.")
    if (aggregation["readCount"] != items or aggregation["writeCount"] != items
            or aggregation["chunkReadCount"] != items or aggregation["chunkWriteCount"] != items
            or aggregation["committedChunks"] != chunks or aggregation["uncommittedChunks"]):
        raise ValueError(f"{aggregation_step} item and committed chunk counts do not match the seed. See job2-steps.json.")


def stage_totals(statements):
    totals = {}
    for statement in statements:
        stage = totals.setdefault(statement["category"], dict.fromkeys(STATEMENT_FIELDS, 0))
        for key in STATEMENT_FIELDS:
            stage[key] += statement.get(key, 0)
    return totals


def check_statements(stages, rows, sellers, sum_calls, *, use_redis=False):
    expected = {"settlement_update": {"rows": sellers}}
    statement_rows = stages.get("fee_statement_insert", {}).get("rows", 0)
    if statement_rows < sellers:
        raise ValueError("Expected at least one saved fee statement per finalized settlement.")
    if use_redis:
        expected["redis_calculation_reader"] = {"calls": 1, "rows": rows}
        unexpected = ("settlement_id_reader", "settlement_sum")
    else:
        expected["settlement_id_reader"] = {"rows": sellers}
        expected["settlement_sum"] = {"calls": sum_calls, "rows": statement_rows}
        unexpected = ("redis_calculation_reader",)
    for stage in (*unexpected, "source_target", "seller_policy", "historical_grade_sum"):
        if stage in stages:
            raise ValueError(f"Unexpected SQL stage {stage}. See db-after.json.")
    for name, fields in expected.items():
        stage = stages.get(name, {})
        if any(stage.get(key) != value for key, value in fields.items()):
            raise ValueError(f"Unexpected SQL counts for {name}. Expected {fields}, found {stage}. See db-after.json.")


def redis_info(benchmark):
    return benchmark.run([*benchmark.compose, "exec", "-T", "settlement-redis", "redis-cli", "INFO", "all"])


def start_redis(benchmark, directory, delay_ms):
    services = ["settlement-redis"]
    if delay_ms is not None:
        services.append("settlement-redis-proxy")
    benchmark.run([*benchmark.compose, "up", "-d", "--wait", "--wait-timeout", "90", *services],
                  log=directory / "docker-redis-up.log")
    network = {"redis_extra_rtt_ms": delay_ms, "redis_ping_avg_ms": None}
    if delay_ms is not None:
        host = "settlement-redis-proxy"
        cli = [*benchmark.compose, "exec", "-T", host, "/toxiproxy-cli"]
        benchmark.run([*cli, "create", "--listen", "0.0.0.0:6379", "--upstream", "settlement-redis:6379", "redis"],
                      log=directory / "redis-proxy-create.log")
        for direction, latency in (("upstream", delay_ms // 2), ("downstream", (delay_ms + 1) // 2)):
            if latency:
                benchmark.run([*cli, "toxic", "add", "--type", "latency", "--" + direction,
                               "--attribute", f"latency={latency}", "redis"],
                              log=directory / f"redis-proxy-{direction}.log")
        probe = benchmark.run([*benchmark.compose, "exec", "-T", "settlement-redis",
                               "redis-cli", "-h", host, "--csv", "--latency", "-i", "1"], timeout=15)
        (directory / "redis-ping.txt").write_text(probe + "\n", encoding="utf-8")
        minimum, maximum, average, samples = probe.split(",")
        network["redis_ping_avg_ms"] = float(average)
        network["redis_ping_samples"] = int(samples)
        if (network["redis_ping_samples"] <= 0 or not float(minimum) <= float(average) <= float(maximum)
                or network["redis_ping_avg_ms"] < delay_ms - 1):
            raise ValueError(f"Unexpected Redis PING latency sample: {probe!r}")
        benchmark.env["BENCH_SETTLEMENT_REDIS_HOST"] = host
    return services, network


def prepare(benchmark, plan, directory, index_layout, *, seed_timeout=None, bulk_seed=False, verify_json_schema=False):
    started = time.monotonic()
    benchmark.start(directory)
    if verify_json_schema:
        json_type = benchmark.sql("""
            SELECT data_type FROM information_schema.columns
            WHERE table_schema = 'public' AND table_name = 'settlements' AND column_name = 'fee_statement_lines';
            """)
        if json_type != "jsonb":
            raise ValueError("Expected settlements.fee_statement_lines to be jsonb before seeding.")
    benchmark.apply_indexes(index_layout)

    with (
        report_seed_progress(benchmark) if bulk_seed else nullcontext(),
        defer_seed_indexes(benchmark, directory) if bulk_seed else nullcontext(),
    ):
        print("  Seeding PREPARING settlements and linked payment/refund calculations", flush=True)
        seed_started = time.monotonic()
        benchmark.seed(plan, directory / "seed-response.json", prepare_calculations=True, timeout=seed_timeout)
        seed_ms = round((time.monotonic() - seed_started) * 1000)
        benchmark.stop_app(directory / "docker-stop-after-seed.log")

    if bulk_seed:
        # The template remains in this cluster during measurement, where autovacuum can still reach it.
        print("  Vacuuming, freezing, and analyzing the seeded database before creating the template", flush=True)
        benchmark.sql("VACUUM (FREEZE, ANALYZE);")
    else:
        benchmark.sql("ANALYZE;")
    benchmark.freeze_comparison_database()
    preparation_ms = round((time.monotonic() - started) * 1000)
    save_json(directory / "preparation-timing.json", {"seed_ms": seed_ms, "preparation_ms": preparation_ms})
    return seed_ms, preparation_ms


def sum_query_count(sellers, chunk_size, sum_group_size):
    full_chunks, remaining_sellers = divmod(sellers, chunk_size)
    return full_chunks * ceil(chunk_size / sum_group_size) + ceil(remaining_sellers / sum_group_size)


def collect(benchmark, plan, directory, chunk_size, aggregation, redis_implementation, delay_ms, prepared,
            *, sum_group_size=None):
    month = plan["target_month"][:7]
    rows = sum(expected_counts(plan).values())
    sellers = plan["seller_count"]
    use_redis = aggregation == "redis"
    chunks = ceil(sellers / (REDIS_PERSISTENCE_CHUNK_SIZE if use_redis else chunk_size))
    aggregation_step = REDIS_AGGREGATION_STEP if use_redis else AGGREGATION_STEP
    seed_ms, preparation_ms = prepared
    started = time.monotonic()
    benchmark.sql("""
        DROP DATABASE IF EXISTS settlement_benchmark;
        CREATE DATABASE settlement_benchmark TEMPLATE settlement_benchmark_prepared STRATEGY FILE_COPY;
    """, database="postgres")
    clone_ms = round((time.monotonic() - started) * 1000)
    profiles = "dev,redis-aggregation" if use_redis else "dev"
    if sum_group_size is not None:
        profiles = f"dev,{SUM_COMPARISON_PROFILE}"
        benchmark.reset_postgres_for_measurement(directory)
    benchmark.env.update(BENCH_SETTLEMENT_BATCH_PROFILES=profiles,
                         BENCH_AGGREGATE_REDIS_IMPLEMENTATION=redis_implementation,
                         BENCH_SETTLEMENT_REDIS_HOST="settlement-redis")
    network = {"redis_extra_rtt_ms": None, "redis_ping_avg_ms": None}
    redis_counters = {}
    if use_redis:
        redis_services, network = start_redis(benchmark, directory, delay_ms)
        redis_before = redis_info(benchmark)
        (directory / "redis-before.txt").write_text(redis_before + "\n", encoding="utf-8")
    before = benchmark.read_sql(SNAPSHOT)
    save_json(directory / "db-before.json", before)

    label = redis_implementation if use_redis else aggregation
    print(f"  Measuring {label} Job 2 for {month}", flush=True)
    arguments = ()
    if use_redis:
        arguments = (
            f"--settlement.batch.aggregate.redis-batch-size={REDIS_CALCULATION_CHUNK_SIZE}",
            f"--settlement.batch.aggregate.redis-save-size={REDIS_PERSISTENCE_CHUNK_SIZE}",
        )
    elif sum_group_size is not None:
        arguments = (f"--settlement.benchmark.aggregate.sum-group-size={sum_group_size}",)
    job, process_ms = benchmark.run_batch_job(
        month, directory, command="aggregate-redis" if use_redis else "aggregate",
        job_name="settlementRedisAggregationJob" if use_redis else "settlementAggregationJob",
        artifact="job2", arguments=arguments)
    benchmark.require_no_db_clients()
    after = benchmark.read_sql(SNAPSHOT)
    save_json(directory / "db-after.json", after)
    if use_redis:
        redis_after = redis_info(benchmark)
        (directory / "redis-after.txt").write_text(redis_after + "\n", encoding="utf-8")
        redis_counters = redis_statistics(redis_before, redis_after)
        benchmark.run([*benchmark.compose, "rm", "--stop", "--force", "--volumes", *redis_services],
                      log=directory / "docker-redis-rm.log")

    steps = log_steps(directory, "job2", job["runId"])
    if use_redis:
        check_steps(steps, rows, ceil(rows / REDIS_CALCULATION_CHUNK_SIZE), REDIS_AGGREGATION_STEP)
        check_steps(steps, sellers, chunks, REDIS_PERSISTENCE_STEP)
    else:
        check_steps(steps, sellers, chunks, aggregation_step)
    metrics, statements = compare_snapshots(before, after, classify=classify_query)
    stages = stage_totals(statements)
    sum_calls = None if use_redis else sum_query_count(sellers, chunk_size, sum_group_size or chunk_size)
    check_statements(stages, rows, sellers, sum_calls, use_redis=use_redis)
    updated = metrics["tables"]["settlement_target_calculations"]["n_tup_upd"]
    if updated:
        raise ValueError(f"Job 2 unexpectedly updated {updated} calculation rows. See db-after.json.")
    return {
        "run_id": job["runId"],
        "rows": rows,
        "sellers": sellers,
        "elapsed_ms": job["elapsedMs"],
        "process_ms": process_ms,
        "db_clone_ms": clone_ms,
        "seed_ms": seed_ms,
        "preparation_ms": preparation_ms,
        **network,
        "aggregation_step": aggregation_step,
        "sum_group_size": None if use_redis else sum_group_size or chunk_size,
        "redis_statistics": redis_counters,
        "steps": steps,
        "sql_stages": stages,
        **metrics,
    }, statements


def redis_statistics(before, after):
    def info_values(output):
        return dict(line.split(":", 1) for line in output.splitlines() if line and not line.startswith("#"))

    baseline = info_values(before)
    final = info_values(after)
    metrics = {"redis_peak_memory_bytes": int(final["used_memory_peak"])}
    for field in ("total_net_input_bytes", "total_net_output_bytes"):
        metrics[f"redis_{field.removeprefix('total_')}"] = int(final[field]) - int(baseline[field])
    for command in REDIS_COMMANDS:
        key = f"cmdstat_{command}"
        start = int(baseline.get(key, "calls=0").partition(",")[0].removeprefix("calls="))
        end = int(final.get(key, "calls=0").partition(",")[0].removeprefix("calls="))
        metrics[f"redis_{command}_calls"] = end - start
    return metrics


def stage_metrics(run):
    stages = run["sql_stages"]
    settlement_sum = stages.get("settlement_sum", {})
    settlement_update = stages["settlement_update"]
    redis_save = run["steps"].get(REDIS_PERSISTENCE_STEP)
    aggregation = run["steps"][run["aggregation_step"]]
    metrics = {
        "settlement_id_reader_sql_ms": stages.get("settlement_id_reader", {}).get("total_exec_time"),
        "settlement_sum_sql_ms": settlement_sum.get("total_exec_time"),
        "settlement_sum_calls": settlement_sum.get("calls"),
        "settlement_sum_rows": settlement_sum.get("rows"),
        "settlement_sum_shared_blocks_read": settlement_sum.get("shared_blks_read"),
        "settlement_sum_shared_blocks_hit": settlement_sum.get("shared_blks_hit"),
        "settlement_sum_block_read_ms": settlement_sum.get("blk_read_time"),
        "settlement_sum_temp_blocks_read": settlement_sum.get("temp_blks_read"),
        "settlement_sum_temp_blocks_written": settlement_sum.get("temp_blks_written"),
        "redis_calculation_reader_sql_ms": stages.get("redis_calculation_reader", {}).get("total_exec_time"),
        "redis_accumulation_writer_ms": aggregation["writeMs"]["total"] if redis_save else None,
        "redis_save_reader_ms": redis_save["readMs"]["total"] if redis_save else None,
        "redis_save_writer_ms": redis_save["writeMs"]["total"] if redis_save else None,
        "settlement_update_sql_ms": settlement_update["total_exec_time"],
        "settlement_update_calls": settlement_update["calls"],
        "settlement_update_rows": settlement_update["rows"],
        "calculation_update_rows": run["tables"]["settlement_target_calculations"]["n_tup_upd"],
    }
    for key in ("peak_memory_bytes", "net_input_bytes", "net_output_bytes",
                *(f"{command}_calls" for command in REDIS_COMMANDS)):
        field = f"redis_{key}"
        metrics[field] = run["redis_statistics"].get(field)
    return metrics


def write_report(directory, runs, statements, aggregation, redis_implementation):
    summary_rows = []
    stage_rows = []
    for run in runs:
        step = run["steps"][run["aggregation_step"]]
        summary_rows.append({
            **{key: run[key] for key in ("run_id", "directory", "rows", "sellers", "repetition", "elapsed_ms",
                                        "process_ms", "db_clone_ms", "seed_ms", "preparation_ms",
                                        "redis_extra_rtt_ms", "redis_ping_avg_ms", "sum_group_size")},
            "aggregation_ms": step["elapsedMs"],
            "persistence_ms": run["steps"].get(REDIS_PERSISTENCE_STEP, {}).get("elapsedMs"),
            "committed_chunks": step["committedChunks"],
            "before_first_read_ms": step.get("beforeFirstReadMs"),
            "reader_ms": step["readMs"]["total"],
            "writer_ms": step["writeMs"]["total"],
            "writer_p95_ms": step["writeMs"]["p95"],
            "wal_bytes": run["wal"]["wal_bytes"],
            **stage_metrics(run),
        })
        for name, stage in sorted(run["sql_stages"].items()):
            stage_rows.append({"run_id": run["run_id"], "rows_input": run["rows"], "sellers": run["sellers"],
                               "stage": name, "ms_per_call": stage["total_exec_time"] / stage["calls"], **stage})
    write_csv(directory / "runs.csv", summary_rows)
    write_csv(directory / "sql_by_stage.csv", stage_rows)
    write_csv(directory / "statement_deltas.csv", statements)

    use_redis = aggregation == "redis"
    label = "Calculation cursor" if use_redis else "SUM"
    measured_stage = "redis_calculation_reader" if use_redis else "settlement_sum"
    backend = f"Redis ({redis_implementation})" if use_redis else "PostgreSQL"
    lines = [
        f"# Settlement Job 2 {backend} benchmark", "",
        "Job time covers aggregation and persistence. Process time also includes JVM startup and shutdown.",
        "Each trial uses a copy of the database prepared once per seller count. Preparation and cloning run outside Job 2.",
        "SQL times are PostgreSQL server execution times. SQL row counts describe returned or affected rows.", "",
        "| Sellers | Calculations | Runs | Job median ms | Job range ms | Aggregation ms | Persistence ms | "
        f"{label} calls | {label} ms total | {label} ms/call | Settlement UPDATE SQL ms |",
        "|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|",
    ]
    for sellers in sorted({run["sellers"] for run in summary_rows}):
        group = [run for run in summary_rows if run["sellers"] == sellers]
        queries = [stage for stage in stage_rows if stage["sellers"] == sellers and stage["stage"] == measured_stage]
        times = [run["elapsed_ms"] for run in group]
        persistence = f"{median(run['persistence_ms'] for run in group):,.1f}" if use_redis else "—"
        lines.append(
            f"| {sellers:,} | {group[0]['rows']:,} | {len(group)} | {median(times):,.1f} | "
            f"{min(times):,}–{max(times):,} | {median(run['aggregation_ms'] for run in group):,.1f} | "
            f"{persistence} | "
            f"{median(q['calls'] for q in queries):,.0f} | "
            f"{median(q['total_exec_time'] for q in queries):,.2f} | {median(q['ms_per_call'] for q in queries):,.3f} | "
            f"{median(run['settlement_update_sql_ms'] for run in group):,.2f} |")
    lines.extend(["", "See `sql_by_stage.csv` for calls, rows, blocks, temporary I/O, and WAL by query stage."])
    if use_redis:
        lines.append("Redis command counters and network bytes are in `redis-before.txt` and `redis-after.txt`. "
                      "INFO command counters can include subcommands executed by Lua. "
                     "Use Job elapsed time to compare the full path, including accumulation and persistence.")
    (directory / "summary.md").write_text("\n".join(lines) + "\n", encoding="utf-8")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--month", default="26-06")
    parser.add_argument("--rows", type=int, default=500_000, help="Fixed measured-month calculation row count.")
    parser.add_argument("--previous-rows", type=int, default=125_000, help="Fixed count of settled prior-month rows.")
    parser.add_argument("--chunk-size", type=int,
                        help="Settlement IDs per database Job 2 chunk. Defaults to 30, or 3000 with --sum-group-sizes.")
    parser.add_argument("--sum-group-sizes", type=int, nargs="+", metavar="IDS",
                        help="Compare PostgreSQL SUM query widths using the same reader and UPDATE chunk size.")
    parser.add_argument("--repeat", type=int, default=1)
    parser.add_argument("--timeout", type=int, default=7200, help="Seconds to wait per batch run or seed request.")
    parser.add_argument("--index-layout", choices=("current", "per-query", "consolidated", "optimized"), default="current")
    parser.add_argument("--aggregation", choices=("postgresql", "redis", "all", "redis-layouts"), default="postgresql",
                        help="Use redis-layouts to compare Hash with HSCAN, BITFIELD with HSCAN, and BITFIELD with GETRANGE.")
    parser.add_argument("--redis-implementation", nargs="+", default=("pipeline",),
                        choices=("pipeline", "lua", "lua-net-derived", "bitfield-fee-range", "bitfield-fee-scan",
                                 "bitfield-fee-scan-ordered", *REDIS_LAYOUTS))
    parser.add_argument("--redis-delay-ms", type=int, nargs="+", metavar="MS",
                        help="Extra Redis RTT in milliseconds. Defaults to 1 for redis-layouts. "
                             "Use 0 for a proxy control without added delay.")
    parser.add_argument("--redis-memory-gib", type=int,
                        help="Redis container memory limit in GiB. Defaults to 1 GiB.")
    parser.add_argument("--output", type=Path)
    parser.add_argument("--keep-db", action="store_true", help="Keep the final or failed benchmark database.")
    parser.add_argument("--dry-run", action="store_true")
    add_distribution_arguments(parser, sellers_nargs="+")
    args = parser.parse_args()
    sum_group_sizes = args.sum_group_sizes
    chunk_size = args.chunk_size
    if chunk_size is None:
        chunk_size = DEFAULT_SUM_COMPARISON_CHUNK_SIZE if sum_group_sizes else 30
    if min(args.rows, args.repeat, chunk_size, args.timeout) < 1:
        parser.error("Rows, repeat, chunk size, and timeout must be positive.")
    if sum_group_sizes is not None:
        if args.aggregation != "postgresql":
            parser.error("--sum-group-sizes requires --aggregation postgresql.")
        if (min(sum_group_sizes) < 1 or max(sum_group_sizes) > chunk_size
                or len(set(sum_group_sizes)) != len(sum_group_sizes)):
            parser.error("SUM group sizes must be distinct and between 1 and the chunk size.")
    use_redis = args.aggregation == "redis"
    compare_all = args.aggregation == "all"
    compare_layouts = args.aggregation == "redis-layouts"
    needs_redis = use_redis or compare_all or compare_layouts
    if tuple(args.redis_implementation) != ("pipeline",) and not use_redis:
        parser.error("--redis-implementation requires --aggregation redis.")
    if len(set(args.redis_implementation)) != len(args.redis_implementation):
        parser.error("Redis implementations must be unique.")
    if args.redis_memory_gib is not None and (args.redis_memory_gib < 1 or not needs_redis):
        parser.error("--redis-memory-gib requires Redis and a positive integer.")
    delays = args.redis_delay_ms
    if compare_layouts and delays is None:
        delays = [DEFAULT_LAYOUT_COMPARISON_REDIS_DELAY_MS]
    if delays is not None and (not needs_redis or min(delays) < 0 or
                               len(set(delays)) != len(delays)):
        parser.error("--redis-delay-ms requires Redis and distinct non-negative delays.")
    seller_counts = args.sellers or DEFAULT_SELLERS
    if len(set(seller_counts)) != len(seller_counts):
        parser.error("Specify each seller count once and use --repeat for repeated runs.")
    try:
        seed_options = dict(vars(args), rows_per_month=args.rows)
        plans = [build_plan(argparse.Namespace(**dict(seed_options, sellers=sellers))) for sellers in seller_counts]
    except (ValueError, OverflowError) as error:
        parser.error(str(error))
    if args.dry_run:
        preview = plans
        if sum_group_sizes is not None:
            preview = {
                "chunk_size": chunk_size,
                "plans": [
                    {**plan, "expected_sum_calls": {
                        size: sum_query_count(plan["seller_count"], chunk_size, size) for size in sum_group_sizes
                    }} for plan in plans
                ],
            }
        print(json.dumps(preview, indent=2))
        return 0

    if args.output is None:
        output_name = "postgresql-sum-groups" if sum_group_sizes is not None else "before"
        if use_redis:
            output_name = "redis" if args.redis_implementation == "pipeline" else f"redis-{args.redis_implementation}"
        if compare_all:
            output_name = "comparison"
        if compare_layouts:
            output_name = "redis-layouts"
        args.output = ROOT / "build" / "settlement-benchmark" / "job2" / output_name
    suite_id = uuid4().hex[:12]
    project = f"jabaclass-benchmark-job2-{suite_id}"
    directory = args.output.resolve() / f"{datetime.now(timezone.utc):%Y%m%dT%H%M%SZ}-{suite_id}"
    directory.mkdir(parents=True)
    benchmark = Benchmark(project, chunk_size=1000, timeout=args.timeout)
    benchmark.env.update(BENCH_AGGREGATE_CHUNK_SIZE=str(chunk_size), BENCH_SETTLEMENT_BATCH_PROFILES="dev")
    extra_services = ()
    redis_memory_gib = None
    if needs_redis:
        redis_memory_gib = args.redis_memory_gib or 1
        benchmark.env["BENCH_SETTLEMENT_REDIS_MEMORY"] = f"{redis_memory_gib}g"
        benchmark.compose.extend(["--profile", "redis-aggregation"])
        extra_services = ("settlement-redis",)
    if delays is not None:
        benchmark.compose.extend(["--profile", "redis-latency"])
        extra_services += ("settlement-redis-proxy",)
    modes = []
    if args.aggregation in ("postgresql", "all"):
        modes.extend(("postgresql", "pipeline", None, size) for size in sum_group_sizes or (None,))
    implementations = {
        "postgresql": (),
        "redis": args.redis_implementation,
        "all": ("pipeline", "lua"),
        "redis-layouts": REDIS_LAYOUTS,
    }[args.aggregation]
    if needs_redis:
        modes.extend(("redis", implementation, delay, None) for delay in delays or (None,)
                     for implementation in implementations)
    compare_modes = len(modes) > 1
    manifest = {"project": project, "database_preparation": "one_template_per_seller_count",
                "calculation_source": "linked_seed_sql", "seed_version": 3,
                "job": {"postgresql": "settlementAggregationJob", "redis": "settlementRedisAggregationJob",
                        "all": None, "redis-layouts": "settlementRedisAggregationJob"}[args.aggregation],
                "aggregation": args.aggregation,
                "redis_implementations": implementations,
                "redis_extra_rtt_ms": delays,
                "redis_memory_gib": redis_memory_gib,
                "redis_calculation_chunk_size": REDIS_CALCULATION_CHUNK_SIZE if needs_redis else None,
                "redis_persistence_chunk_size": REDIS_PERSISTENCE_CHUNK_SIZE if needs_redis else None,
                "chunk_size": chunk_size, "sum_group_sizes": sum_group_sizes, "plans": plans,
                "repeat": args.repeat, "index_layout": args.index_layout, "keep_db": args.keep_db}
    if sum_group_sizes is not None:
        manifest["database_start_state"] = "checkpoint_and_postgres_restart_per_run"
    if use_redis:
        manifest["redis_implementation"] = args.redis_implementation
    save_json(directory / "manifest.json", manifest)
    print(f"Results: {directory}\nDocker project: {project}", flush=True)
    reports = {}
    for aggregation, implementation, delay, sum_group_size in modes:
        name = aggregation if aggregation == "postgresql" else f"redis-{implementation}"
        if sum_group_size is not None:
            name += f"-sum-{sum_group_size}"
        if delay is not None:
            name += f"-rtt{delay}ms"
        report_dir = directory / name if compare_modes else directory
        report_dir.mkdir(exist_ok=True)
        reports[aggregation, implementation, delay, sum_group_size] = (name, report_dir, [], [])
    comparison = []
    current = directory
    try:
        manifest["docker_vm_arch_cpus_mem_bytes"] = benchmark.run(
            ["docker", "info", "--format", "{{.Architecture}} {{.NCPU}} {{.MemTotal}}"])
        save_json(directory / "manifest.json", manifest)
        benchmark.run(["./gradlew", ":service:settlement:benchmarkBootJar"], log=directory / "gradle-build.log")
        benchmark.run([*benchmark.compose, "--profile", "batch", "build", "settlement", "settlement-batch"],
                      log=directory / "docker-build.log")
        for plan_number, plan in enumerate(plans, start=1):
            sellers = plan["seller_count"]
            current = directory / f"prepare-{sellers}-sellers"
            current.mkdir()
            print(f"Preparing {args.rows:,} calculations / {sellers:,} sellers", flush=True)
            benchmark.env["BENCH_SETTLEMENT_BATCH_PROFILES"] = "dev"
            prepared = prepare(benchmark, plan, current, args.index_layout)
            for repetition in range(1, args.repeat + 1):
                offset = (repetition - 1) % len(modes)
                for mode in modes[offset:] + modes[:offset]:
                    aggregation, implementation, delay, sum_group_size = mode
                    name, report_dir, runs, statements = reports[mode]
                    current = report_dir / f"{len(runs) + 1:03d}-{sellers}-sellers-r{repetition}"
                    current.mkdir()
                    print(f"  {name}, repetition {repetition}/{args.repeat}", flush=True)
                    metrics, sql = collect(benchmark, plan, current, chunk_size, aggregation,
                                           implementation, delay, prepared, sum_group_size=sum_group_size)
                    save_json(current / "metrics.json", metrics)
                    runs.append({"directory": current.name, "repetition": repetition, **metrics})
                    statements.extend({"run_id": metrics["run_id"], "rows_input": args.rows, "sellers": sellers, **row}
                                      for row in sql)
                    write_report(report_dir, runs, statements, aggregation, implementation)
                    if compare_modes:
                        steps = metrics["steps"]
                        comparison.append({"mode": name, "rows": metrics["rows"], "sellers": sellers, "repetition": repetition,
                                           "chunk_size": chunk_size, "sum_group_size": metrics["sum_group_size"],
                                           "elapsed_ms": metrics["elapsed_ms"],
                                           "aggregation_ms": steps[metrics["aggregation_step"]]["elapsedMs"],
                                           "persistence_ms": steps.get(REDIS_PERSISTENCE_STEP, {}).get("elapsedMs"),
                                           **stage_metrics(metrics),
                                           "db_clone_ms": metrics["db_clone_ms"],
                                           "redis_extra_rtt_ms": delay,
                                           "redis_ping_avg_ms": metrics["redis_ping_avg_ms"],
                                           "directory": str(current.relative_to(directory))})
                        write_csv(directory / "comparison.csv", comparison)
            final_run = plan_number == len(plans)
            benchmark.cleanup(current, keep_db=final_run and args.keep_db, remove_images=final_run,
                              extra_services=extra_services)
    except (OSError, KeyError, ValueError, RuntimeError, subprocess.SubprocessError, KeyboardInterrupt) as error:
        error_path = current / "error.txt"
        try:
            error_path.write_text(f"{type(error).__name__}: {error}\n", encoding="utf-8")
        except OSError as log_error:
            print(f"Could not save {error_path}: {log_error}", flush=True)
        benchmark.save_failure_logs(current, batch_artifact="job2")
        try:
            benchmark.cleanup(current, keep_db=args.keep_db, remove_images=True, extra_services=extra_services)
        except (OSError, RuntimeError, subprocess.SubprocessError) as cleanup_error:
            print(f"Could not finish Docker cleanup for {project}: {cleanup_error}", flush=True)
        print(f"Stopped. {type(error).__name__}: {error}. See {error_path}.", flush=True)
        return 1
    if args.keep_db:
        print(f"PostgreSQL retained: {project}", flush=True)
    print(f"Report: {directory / ('comparison.csv' if compare_modes else 'summary.md')}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())

#!/usr/bin/env python3
"""Measure Job 3 worker configurations under a fixed resource budget."""

import argparse
from contextlib import contextmanager
from datetime import date, datetime, timedelta, timezone
import json
import math
from pathlib import Path
import re
import signal
import statistics
import subprocess
import sys
from threading import Event, Thread
import time
from uuid import uuid4
from zoneinfo import ZoneInfo

from settlement_benchmark_job1 import Benchmark, SCRIPTS, file_sha256, save_json
from settlement_benchmark_job3_resources import cgroup_metrics, jvm_memory_metrics, read_cgroup
from settlement_benchmark_job3_timing import dispatch_timing_metrics
from settlement_benchmark_report import write_csv
from settlement_benchmark_seed import ROOT


MOCK = "toss-payout-mock-benchmark"
MOCK_BASE_URL = f"http://{MOCK}:9006"
DISPATCH_LOGGER = "jabaclass.settlement.application.service.payout.PayoutDispatchService"
READER_LOGGER = "jabaclass.settlement.infrastructure.batch.reader.PayoutDispatchItemReader"
WRITER_LOGGER = "jabaclass.settlement.infrastructure.batch.writer.PayoutDispatchItemWriter"
HTTP_TIME = re.compile(r"\[PAYOUT_HTTP\] elapsedMs=(\d+)")
READER_TIME = re.compile(r"\[PAYOUT_READ\] elapsedNs=(\d+) found=(true|false)")
GC_PAUSE = re.compile(r"GC\(\d+\) Pause .*? (\d+(?:\.\d+)?)ms$")
MEMORY_UNIT = {"B": 1, "KiB": 1024, "MiB": 1024**2, "GiB": 1024**3,
               "kB": 1000, "MB": 1000**2, "GB": 1000**3}


def memory_bytes(value):
    match = re.fullmatch(r"(\d+(?:\.\d+)?)\s*(KiB|MiB|GiB|kB|MB|GB|B)", value.strip())
    return round(float(match[1]) * MEMORY_UNIT[match[2]]) if match else None


@contextmanager
def monitor_resources(benchmark, container, output, db, mock, *, sample_cgroup=False):
    stop = Event()
    samples = []
    cgroup_samples = []
    errors = []
    started = time.monotonic()

    def sample():
        command = ["docker", "stats", "--no-stream", "--format", "{{json .}}", container, db, mock]
        while not stop.is_set():
            if sample_cgroup:
                try:
                    counters = read_cgroup(benchmark, container)
                    if counters:
                        cgroup_samples.append({"seconds": round(time.monotonic() - started, 2), **counters})
                except (ValueError, RuntimeError, subprocess.TimeoutExpired) as error:
                    if not stop.is_set():
                        errors.append(f"cgroup: {error}")
            try:
                stats = benchmark.run(command, timeout=8)
                for line in stats.splitlines():
                    data = json.loads(line)
                    samples.append({
                        "seconds": round(time.monotonic() - started, 2),
                        "container": data["Name"],
                        "cpu_pct_one_core": float(data["CPUPerc"].rstrip("%")),
                        "memory_bytes": memory_bytes(data["MemUsage"].split("/")[0]),
                        "pids": data["PIDs"],
                    })
            except (ValueError, KeyError, RuntimeError, subprocess.TimeoutExpired) as error:
                if not stop.is_set():
                    errors.append(str(error))
            stop.wait(2)

    observer = Thread(target=sample, name="job3-docker-stats", daemon=True)
    observer.start()
    try:
        yield
    finally:
        stop.set()
        observer.join()
        save_json(output, {"samples": samples, "cgroup_samples": cgroup_samples, "errors": errors})


def resource_summary(samples, containers):
    summary = {}
    for role, container in containers.items():
        rows = [sample for sample in samples if sample["container"] == container]
        cpu = [sample["cpu_pct_one_core"] for sample in rows]
        mem = [sample["memory_bytes"] for sample in rows if sample["memory_bytes"] is not None]
        pids = [int(sample["pids"]) for sample in rows if str(sample["pids"]).isdigit()]
        summary.update({
            f"{role}_samples": len(rows),
            f"{role}_avg_cpu_pct_one_core": round(statistics.mean(cpu), 2) if cpu else None,
            f"{role}_max_cpu_pct_one_core": max(cpu, default=None),
            f"{role}_max_sampled_memory_mib": round(max(mem) / 1024**2, 2) if mem else None,
            f"{role}_max_sampled_pids": max(pids, default=None),
        })
    return summary


def reader_metrics(log):
    samples = READER_TIME.findall(log)
    batches = [int(nanos) / 1_000_000 for nanos, found in samples if found == "true"]
    batches_ms = sorted(batches)
    last_batches = sorted(batches[-100:])
    total_ms = sum(int(nanos) for nanos, _ in samples) / 1_000_000
    return {
        "reader_batches": len(batches_ms),
        "reader_total_ms": round(total_ms, 3) if samples else None,
        "reader_p50_ms": round(statistics.median(batches_ms), 3) if batches_ms else None,
        "reader_p95_ms": round(batches_ms[math.ceil(len(batches_ms) * .95) - 1], 3) if batches_ms else None,
        "reader_max_ms": round(batches_ms[-1], 3) if batches_ms else None,
        "reader_last_100_p95_ms": round(last_batches[math.ceil(len(last_batches) * .95) - 1], 3)
        if last_batches else None,
        "reader_last_100_max_ms": round(last_batches[-1], 3) if last_batches else None,
        "reader_batches_per_active_second": round(len(batches_ms) * 1000 / total_ms, 2) if total_ms else None,
    }


def reader_sql_metrics(benchmark, name, query_prefix):
    stats = json.loads(benchmark.sql("""
        SELECT json_build_object(
            'calls', sum(calls), 'rows', sum(rows),
            'ms', round(sum(total_exec_time)::numeric, 3),
            'shared_blks_read', sum(shared_blks_read), 'shared_blks_hit', sum(shared_blks_hit)
        )
        FROM pg_stat_statements
        WHERE dbid = (SELECT oid FROM pg_database WHERE datname = current_database())
          AND regexp_replace(query, '[[:space:]]+', ' ', 'g') LIKE :'prefix';
        """, prefix=query_prefix + "%"))
    calls = stats["calls"]
    stats["mean_ms"] = round(stats["ms"] / calls, 3) if calls else None
    return {f"{name}_sql_{key}": value for key, value in stats.items()}


def prepare(benchmark, directory, month, sellers, *, prepare_batches=None):
    benchmark.start(directory)
    month_start = date.fromisoformat(f"{month}-01")
    timestamp = datetime.combine(month_start, datetime.min.time()).isoformat()
    seed = (SCRIPTS / "settlement_benchmark_job3_seed.sql").read_text(encoding="utf-8")
    benchmark.sql(seed, month=month, sellers=sellers, created_at=timestamp)
    benchmark.stop_app(directory / "docker-stop-api.log")
    if prepare_batches is not None:
        prepare_batches()
    benchmark.sql("""
        ALTER DATABASE settlement_benchmark RENAME TO settlement_benchmark_prepared;
        ALTER DATABASE settlement_benchmark_prepared ALLOW_CONNECTIONS false;
        """, database="postgres")


def measure_dispatch(benchmark, directory, month, workers, interval, *, options=(), allow_failure=False):
    benchmark.restore_comparison_database(directory, index_layout="current")
    benchmark.reset_postgres_for_measurement(directory)
    benchmark.run([*benchmark.compose, "up", "-d", "--wait", "--wait-timeout", "90", "--no-build",
                   "--force-recreate", MOCK], log=directory / "docker-mock.log")
    db = benchmark.run([*benchmark.compose, "ps", "-q", "settlement-db"])
    mock = benchmark.run([*benchmark.compose, "ps", "-q", MOCK])
    db_name = benchmark.run(["docker", "inspect", "--format", "{{.Name}}", db]).lstrip("/")
    mock_name = benchmark.run(["docker", "inspect", "--format", "{{.Name}}", mock]).lstrip("/")

    def monitor(container):
        return monitor_resources(benchmark, container, directory / "resources.json", db_name, mock_name,
                                 sample_cgroup=allow_failure)

    command = "transfer" if workers == 1 else "transfer-parallel"
    job_name = "settlementTossPayoutJob" if workers == 1 else "settlementTossPayoutParallelJob"
    arguments = [f"--clients.payout.base-url={MOCK_BASE_URL}", f"--logging.level.{DISPATCH_LOGGER}=DEBUG",
                 f"--settlement.batch.payout.request-interval-ms={interval}", *options]
    if allow_failure:
        arguments.extend((f"--logging.level.{READER_LOGGER}=DEBUG", f"--logging.level.{WRITER_LOGGER}=DEBUG"))
    if workers > 1:
        arguments.append(f"--settlement.batch.payout.parallelism={workers}")
    result, process_ms = benchmark.run_batch_job(month, directory, command=command, job_name=job_name,
                                                 artifact="job3", arguments=arguments, monitor=monitor,
                                                 allow_failure=allow_failure)
    states = json.loads(benchmark.sql("""
        SELECT json_build_object(
            'settlements', (SELECT count(*) FROM settlements),
            'pending_settlements', (SELECT count(*) FROM settlements WHERE status = 'PENDING'),
            'batches', (SELECT count(*) FROM payout_batches),
            'accepted_batches', (SELECT count(*) FROM payout_batches WHERE status = 'ACCEPTED'),
            'attempts', (SELECT coalesce(sum(attempt_count), 0) FROM payout_batches),
            'items', (SELECT count(*) FROM payout_items),
            'accepted_items', (SELECT count(*) FROM payout_items
                              WHERE status = 'ACCEPTED' AND toss_payout_id IS NOT NULL));
        """))
    save_json(directory / "counts.json", states)

    top_sql = json.loads(benchmark.sql("""
        SELECT coalesce(json_agg(report), '[]'::json) FROM (
            SELECT left(query, 220) AS query, calls, rows, round(total_exec_time::numeric, 2) AS exec_ms,
                   shared_blks_read, wal_bytes
            FROM pg_stat_statements WHERE dbid = (SELECT oid FROM pg_database WHERE datname = current_database())
            ORDER BY total_exec_time DESC LIMIT 15
        ) AS report;
        """))
    save_json(directory / "top-sql.json", top_sql)
    log = (directory / "job3.log").read_text(encoding="utf-8")
    http = sorted(int(value) for value in HTTP_TIME.findall(log))
    gc = [float(match[1]) for line in log.splitlines() if (match := GC_PAUSE.search(line))]
    if not http and not allow_failure:
        raise RuntimeError(f"No HTTP POST timings in {directory / 'job3.log'}")

    elapsed_ms = result.get("elapsedMs")
    resources = json.loads((directory / "resources.json").read_text(encoding="utf-8"))
    runtime = json.loads((directory / "job3-result.json").read_text(encoding="utf-8"))
    counts = resource_summary(resources["samples"], {"batch": runtime["container"], "db": db_name, "mock": mock_name})
    metrics = {
        "workers": workers, "http_posts": len(http),
        "job_ms": elapsed_ms, "process_ms": process_ms,
        "sellers_per_second": round(states["accepted_items"] * 1000 / elapsed_ms, 2) if elapsed_ms else None,
        "http_p50_ms": statistics.median(http) if http else None,
        "http_p95_ms": http[math.ceil(len(http) * .95) - 1] if http else None,
        "http_max_ms": max(http, default=None), "gc_pauses": len(gc), "gc_pause_total_ms": round(sum(gc), 2),
        "gc_max_pause_ms": max(gc, default=0), **counts, **jvm_memory_metrics(log),
    }
    if allow_failure:
        container = runtime["runtime"]
        metrics.update({
            "batch_completed": result["completed"], "batch_exit_code": container["exit_code"],
            "container_oom_killed": container["oom_killed"], "batch_cpu_limit": container["cpus"],
            "batch_memory_limit_mib": container["memory_bytes"] / 1024**2,
            "accepted_items": states["accepted_items"],
            **reader_metrics(log),
            **dispatch_timing_metrics(log, workers, directory),
            **reader_sql_metrics(benchmark, "candidate_cursor", "SELECT s.id FROM settlements s"),
            **reader_sql_metrics(benchmark, "candidate_selection", "SELECT s.id, d.destination"),
            **cgroup_metrics(resources["cgroup_samples"]),
        })
    return metrics, states


def check_counts(directory, states, sellers, batches, retries):
    expected = dict(settlements=sellers, pending_settlements=sellers, batches=batches,
                    accepted_batches=batches, attempts=batches + retries, items=sellers, accepted_items=sellers)
    if states != expected:
        raise RuntimeError(f"Unexpected Job 3 counts. See {directory / 'counts.json'}")


def collect(benchmark, directory, root, month, sellers, workers, repetition, interval, *, max_parallelism):
    metrics, states = measure_dispatch(
        benchmark, directory, month, workers, interval,
        options=(f"--settlement.batch.payout.max-parallelism={max_parallelism}",),
        allow_failure=True,
    )
    batches = (sellers + 99) // 100
    detail = ""
    if metrics["container_oom_killed"] or metrics["jvm_oom"] or metrics["batch_cgroup_oom_kills"]:
        status = "OOM"
    elif not metrics["batch_completed"]:
        status = "FAILED"
    else:
        try:
            check_counts(directory, states, sellers, batches, 0)
            if metrics["http_posts"] != batches:
                raise RuntimeError(f"Expected {batches} HTTP POST timings.")
        except RuntimeError as error:
            status = "INCOMPLETE"
            detail = str(error)
        else:
            status = "COMPLETED"
    print(f"  {status}, accepted {states['accepted_items']:,}/{sellers:,}", flush=True)
    return {"repeat": repetition, "sellers": sellers, "status": status, "detail": detail, **metrics,
            "directory": str(directory.relative_to(root))}


def summarize_workers(summaries, order):
    result = []
    for workers in order:
        rows = [row for row in summaries if row["workers"] == workers]
        completed = [row for row in rows if row["status"] == "COMPLETED"]
        oom_runs = sum(row["status"] == "OOM" for row in rows)
        peak_memory = [row["batch_max_sampled_memory_mib"] for row in rows
                       if row["batch_max_sampled_memory_mib"] is not None]
        peak_pids = [row["batch_max_sampled_pids"] for row in rows if row["batch_max_sampled_pids"] is not None]
        cpu = [row["batch_avg_cpu_pct_one_core"] for row in rows if row["batch_avg_cpu_pct_one_core"] is not None]
        result.append({
            "workers": workers, "runs": len(rows), "completed_runs": len(completed),
            "oom_runs": oom_runs, "other_failures": len(rows) - len(completed) - oom_runs,
            "median_sellers_per_second": statistics.median(row["sellers_per_second"] for row in completed)
            if completed else None,
            "min_sellers_per_second": min((row["sellers_per_second"] for row in completed), default=None),
            "median_job_ms": statistics.median(row["job_ms"] for row in completed) if completed else None,
            "max_job_ms": max((row["job_ms"] for row in completed), default=None),
            "median_avg_cpu_pct_one_core": statistics.median(cpu) if cpu else None,
            "max_sampled_memory_mib": max(peak_memory, default=None),
            "max_cgroup_memory_peak_mib": max((row["batch_cgroup_memory_peak_mib"] for row in rows
                                              if row["batch_cgroup_memory_peak_mib"] is not None), default=None),
            "max_cpu_throttled_period_pct": max((row["batch_cpu_throttled_period_pct"] for row in rows
                                                 if row["batch_cpu_throttled_period_pct"] is not None), default=None),
            "max_gc_pause_total_ms": max(row["gc_pause_total_ms"] for row in rows),
            "max_sampled_pids": max(peak_pids, default=None),
            "max_reader_p95_ms": max((row["reader_p95_ms"] for row in rows if row["reader_p95_ms"] is not None),
                                     default=None),
        })
    return result


def job3_benchmark(project, timeout, delay_ms):
    benchmark = Benchmark(project, 1000, timeout)
    benchmark.compose.extend(["--profile", "payout-benchmark"])
    benchmark.env.update(BENCH_SETTLEMENT_API_PROFILES="dev", BENCH_SETTLEMENT_BATCH_PROFILES="dev",
                         BENCH_PAYOUT_DELAY_MS=str(delay_ms),
                         BENCH_SETTLEMENT_BATCH_JAVA_OPTIONS="-Xms512m -Xmx2g -XX:+UseG1GC -Xlog:gc:stdout:uptime,tags")
    benchmark.app_images += (f"{project}-{MOCK}:latest",)
    return benchmark


def install_shutdown_handlers():
    def interrupt(signum, _frame):
        raise KeyboardInterrupt(f"Received {signal.Signals(signum).name}")

    signal.signal(signal.SIGTERM, interrupt)
    signal.signal(signal.SIGHUP, interrupt)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--month", help="Closed settlement month in YYYY-MM or YY-MM format.")
    parser.add_argument("--sellers", type=int, default=100_000)
    parser.add_argument("--workers", nargs="+", type=int, choices=range(1, 25), default=[2, 4, 6, 8, 10, 12, 14, 16])
    parser.add_argument("--repeat", type=int, default=1, help="Repetitions per mode, reversing order each time.")
    parser.add_argument("--delay-ms", type=int, default=80, help="Round-trip delay injected once per mock response.")
    parser.add_argument("--request-interval-ms", type=int, default=50, help="Minimum POST admission interval for both modes.")
    parser.add_argument("--timeout", type=int, default=21600, help="Seconds to wait for each batch container.")
    parser.add_argument("--output", type=Path, default=ROOT / "build/settlement-benchmark/job3")
    args = parser.parse_args()
    if min(args.sellers, args.repeat, args.timeout) <= 0 or not 0 <= args.delay_ms < 5000 or args.request_interval_ms < 0:
        parser.error("Use positive seller, repeat and timeout values, a mock delay in [0, 5000) and a nonnegative interval.")
    if len(set(args.workers)) != len(args.workers):
        parser.error("Duplicate worker counts are not allowed.")
    current_month = datetime.now(ZoneInfo("Asia/Seoul")).date().replace(day=1)
    try:
        month = args.month or (current_month - timedelta(days=1)).strftime("%Y-%m")
        if re.fullmatch(r"[0-9]{2}-[0-9]{2}", month):
            month = "20" + month
        if date.fromisoformat(f"{month}-01") >= current_month:
            parser.error("Choose a closed settlement month in Asia/Seoul.")
    except ValueError:
        parser.error("Use --month YYYY-MM or YY-MM.")
    tag = uuid4().hex[:12]
    project = f"jabaclass-benchmark-job3-{tag}"
    directory = args.output.resolve() / f"{datetime.now(timezone.utc):%Y%m%dT%H%M%SZ}-{tag}"
    directory.mkdir(parents=True)
    benchmark = job3_benchmark(project, args.timeout, args.delay_ms)
    order = args.workers
    max_parallelism = max(16, max(order))
    artifacts = [ROOT / "service/settlement/api/build/libs/settlement-api-benchmark.jar",
                 ROOT / "service/settlement/batch/build/libs/settlement-batch-benchmark.jar",
                 *sorted((ROOT / "service/toss-payout-mock/build/libs").glob("*.jar"))]
    print(f"Results: {directory}\nDocker project: {project}", flush=True)
    current = directory
    try:
        if len(artifacts) != 3 or not all(path.is_file() for path in artifacts):
            raise ValueError("Build the JARs first with ./gradlew :service:settlement:benchmarkBootJar :service:toss-payout-mock:bootJar")
        save_json(directory / "manifest.json", {
            "month": month, "sellers": args.sellers, "workers": order, "repeat": args.repeat,
            "mock_delay_ms": args.delay_ms, "request_interval_ms": args.request_interval_ms,
            "max_parallelism": max_parallelism,
            "docker_vm": benchmark.run(["docker", "info", "--format", "{{.Architecture}} {{.NCPU}} {{.MemTotal}}"], timeout=30),
            "jars": {str(path.relative_to(ROOT)): file_sha256(path) for path in artifacts},
        })
        benchmark.run([*benchmark.compose, "build", "settlement", "settlement-batch", MOCK],
                      log=directory / "docker-build.log")
        print(f"Preparing {args.sellers:,} positive settlements and destinations", flush=True)
        prepare(benchmark, directory, month, args.sellers)
        summaries = []
        for repetition in range(1, args.repeat + 1):
            for workers in order if repetition % 2 else reversed(order):
                current = directory / f"r{repetition}-workers-{workers}"
                current.mkdir()
                print(f"Running {workers} worker(s), repetition {repetition}/{args.repeat}", flush=True)
                summaries.append(collect(benchmark, current, directory, month, args.sellers, workers,
                                         repetition, args.request_interval_ms, max_parallelism=max_parallelism))
                write_csv(directory / "runs.csv", summaries)
        comparisons = []
        for row in summaries:
            if row["workers"] == order[0] or row["status"] != "COMPLETED":
                continue
            baseline = next(r for r in summaries if r["repeat"] == row["repeat"] and r["workers"] == order[0])
            if baseline["status"] != "COMPLETED":
                continue
            comparisons.append({
                "repeat": row["repeat"], "workers": row["workers"], "baseline_workers": baseline["workers"],
                "baseline_ms": baseline["job_ms"], "job_ms": row["job_ms"],
                "speedup": round(baseline["job_ms"] / row["job_ms"], 3),
                "elapsed_reduction_pct": round(100 * (baseline["job_ms"] - row["job_ms"]) / baseline["job_ms"], 2),
                "baseline_max_sampled_memory_mib": baseline["batch_max_sampled_memory_mib"],
                "max_sampled_memory_mib": row["batch_max_sampled_memory_mib"],
                "baseline_http_p95_ms": baseline["http_p95_ms"], "http_p95_ms": row["http_p95_ms"],
            })
        write_csv(directory / "comparison.csv", comparisons)
        write_csv(directory / "worker-summary.csv", summarize_workers(summaries, order))
    except (ValueError, RuntimeError, OSError, subprocess.SubprocessError, KeyboardInterrupt) as error:
        (current / "error.txt").write_text(f"{type(error).__name__}: {error}\n", encoding="utf-8")
        benchmark.save_failure_logs(current, batch_artifact="job3")
        print(f"Stopped. See {current / 'error.txt'}", file=sys.stderr)
        return 1
    finally:
        benchmark.cleanup(directory, keep_db=False, remove_images=False)
    return 0


if __name__ == "__main__":
    install_shutdown_handlers()
    sys.exit(main())

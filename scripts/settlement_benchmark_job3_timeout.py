#!/usr/bin/env python3
"""Compare the Spring Batch chunk with completion-ordered writing during payout retries."""

import argparse
from collections import Counter, defaultdict
from datetime import date, datetime, timezone
import json
import math
from pathlib import Path
import re
import subprocess
import sys
from uuid import uuid4
from zoneinfo import ZoneInfo

from settlement_benchmark_job1 import save_json
from settlement_benchmark_job3 import (
    MOCK, MOCK_BASE_URL, check_counts, install_shutdown_handlers, job3_benchmark, measure_dispatch, prepare,
)
from settlement_benchmark_report import write_csv
from settlement_benchmark_seed import ROOT


WRITER_LOGGER = "jabaclass.settlement.infrastructure.batch.writer.PayoutDispatchItemWriter"
HTTP = re.compile(r"\[PAYOUT_HTTP\] elapsedMs=(\d+) batchId=(\S+) outcome=(\S+) code=(\S+) "
                  r"startedNs=(-?\d+) completedNs=(-?\d+)")
WRITER = re.compile(r"\[PAYOUT_WRITER\] batchId=(\S+) waitNs=(\d+) writeNs=(\d+) "
                    r"committedNs=(-?\d+) outcome=(\S+)")
LEDGER = re.compile(r"\[BENCHMARK_PAYOUT_LEDGER\] key=(\S+) event=(ACCEPTED|REPLAYED) delayed=(true|false)")
IMPLEMENTATIONS = {
    "chunk": "dev,payout-benchmark-routing",
    "completion-order": "dev,payout-benchmark-routing,payout-completion-order",
}
TIMEOUT_BASE_URL = f"{MOCK_BASE_URL}/benchmark/timeout"


def payout_fixture(benchmark):
    return json.loads(benchmark.sql("""
        SELECT coalesce(json_agg(ready ORDER BY ready.id), '[]'::json)
        FROM (
            SELECT b.id, b.idempotency_key AS key, count(*) AS item_count
            FROM payout_batches b JOIN payout_items i ON i.batch_id = b.id
            WHERE b.status = 'PREPARED'
            GROUP BY b.id, b.idempotency_key
        ) ready;
        """))


def percentile_ms(values, percentile):
    ordered = sorted(values)
    return round(ordered[math.ceil(len(ordered) * percentile) - 1] / 1_000_000, 3)


def retry_intervals(attempts, delayed_ids):
    merged = []
    intervals = sorted((attempts[batch_id][0]["started_ns"], attempts[batch_id][-1]["completed_ns"])
                       for batch_id in delayed_ids)
    for start, end in intervals:
        if merged and start <= merged[-1][1]:
            merged[-1] = (merged[-1][0], max(end, merged[-1][1]))
        else:
            merged.append((start, end))
    return merged


def verify_and_summarize(directory, fixture, delayed_ids, read_timeout_ms):
    batches = {batch["id"]: batch for batch in fixture}
    attempts = defaultdict(list)
    writers = defaultdict(list)
    log = (directory / "job3.log").read_text(encoding="utf-8")
    for elapsed, batch_id, outcome, code, started, completed in HTTP.findall(log):
        attempts[batch_id].append({"http_ms": int(elapsed), "outcome": outcome, "code": code,
                                   "started_ns": int(started), "completed_ns": int(completed)})
    for batch_id, wait, write, committed, outcome in WRITER.findall(log):
        writers[batch_id].append({"wait_ns": int(wait), "write_ns": int(write),
                                  "committed_ns": int(committed), "outcome": outcome})
    observed = {}
    for batch_id in batches:
        history = attempts.get(batch_id, [])
        writes = writers.get(batch_id, [])
        outcomes = ["UNCERTAIN", "ACCEPTED"] if batch_id in delayed_ids else ["ACCEPTED"]
        if ([event["outcome"] for event in history] != outcomes
                or any(event["code"] != "PAYOUT_RESPONSE_UNCERTAIN" or event["http_ms"] < read_timeout_ms
                       for event in history[:-1])
                or [event["outcome"] for event in writes] != ["ACCEPTED"]):
            raise RuntimeError(f"Unexpected HTTP or Writer trace for payout batch {batch_id}: {history}, {writes}")
        observed[batch_id] = {"delayed": batch_id in delayed_ids, **batches[batch_id],
                              "attempts": history, "writer": writes[0]}
    if attempts.keys() != batches.keys() or writers.keys() != batches.keys():
        raise RuntimeError("Payout trace includes an unexpected or missing batch.")
    save_json(directory / "payout-timings.json", observed)

    events = Counter(LEDGER.findall((directory / "mock-ledger.log").read_text(encoding="utf-8")))
    expected = Counter((batch["key"], "ACCEPTED", "true" if batch["id"] in delayed_ids else "false")
                       for batch in fixture)
    expected.update((batches[batch_id]["key"], "REPLAYED", "true") for batch_id in delayed_ids)
    if events != expected:
        raise RuntimeError(f"Unexpected mock payout ledger. See {directory / 'mock-ledger.log'}")

    normal = [batch for batch in observed.values() if not batch["delayed"]]
    blocked = retry_intervals(attempts, delayed_ids)
    window_ns = sum(end - start for start, end in blocked)
    stored = sum(batch["item_count"] for batch in normal
                 if any(start <= batch["writer"]["committed_ns"] <= end for start, end in blocked))
    return {
        "normal_writer_wait_p50_ms": percentile_ms([row["writer"]["wait_ns"] for row in normal], .50),
        "normal_writer_wait_p95_ms": percentile_ms([row["writer"]["wait_ns"] for row in normal], .95),
        "normal_writer_wait_p99_ms": percentile_ms([row["writer"]["wait_ns"] for row in normal], .99),
        "normal_db_write_p95_ms": percentile_ms([row["writer"]["write_ns"] for row in normal], .95),
        "retry_window_seconds": round(window_ns / 1e9, 3),
        "normal_items_stored_during_retry": stored,
        "normal_items_per_second_during_retry": round(stored * 1e9 / window_ns, 2),
        "mock_first_acceptances": len(fixture), "mock_replays": len(delayed_ids),
        "duplicate_mock_acceptances": 0,
    }


def run_comparison(benchmark, directory, args, month):
    benchmark.run([*benchmark.compose, "build", "settlement", "settlement-batch", MOCK],
                  log=directory / "docker-build.log")
    fixture_dir = directory / "fixture"
    fixture_dir.mkdir()

    def prepare_batches():
        benchmark.run_batch_job(
            month, fixture_dir, command="transfer", job_name="settlementTossPayoutJob", artifact="prepare",
            arguments=("--spring.profiles.active=dev,payout-benchmark-prepare",
                       f"--clients.payout.base-url={MOCK_BASE_URL}"),
        )
        save_json(fixture_dir / "prepared-batches.json", payout_fixture(benchmark))

    print(f"Preparing {args.sellers:,} settlements and payout requests", flush=True)
    prepare(benchmark, fixture_dir, month, args.sellers, prepare_batches=prepare_batches)
    fixture = json.loads((fixture_dir / "prepared-batches.json").read_text(encoding="utf-8"))
    if len(fixture) != (args.sellers + 99) // 100 or sum(row["item_count"] for row in fixture) != args.sellers:
        raise RuntimeError("Prepared payout fixture does not cover the requested settlements.")
    delayed = fixture[args.timeout_every - 1::args.timeout_every]
    delayed_ids = {batch["id"] for batch in delayed}
    save_json(fixture_dir / "timeout-batches.json", delayed)
    delayed_keys = ",".join(batch["key"] for batch in delayed)
    runs = []
    comparisons = []
    for repeat in range(1, args.repeat + 1):
        order = list(IMPLEMENTATIONS)
        if repeat % 2 == 0:
            order.reverse()
        by_mode = {}
        for mode in order:
            current = directory / f"r{repeat}-{mode}"
            current.mkdir()
            print(f"Running {mode}, {args.workers} workers, {len(delayed)} first-attempt timeouts", flush=True)
            metrics, states = measure_dispatch(
                benchmark, current, month, args.workers, args.request_interval_ms,
                options=(f"--spring.profiles.active={IMPLEMENTATIONS[mode]}",
                         f"--logging.level.{WRITER_LOGGER}=DEBUG",
                         f"--clients.transfer.read-timeout-ms={args.read_timeout_ms}",
                         f"--settlement.benchmark.payout.delay-base-url={TIMEOUT_BASE_URL}",
                         f"--settlement.benchmark.payout.delay-keys={delayed_keys}",
                         "--settlement.batch.payout.immediate-attempts=2"),
            )
            check_counts(current, states, args.sellers, len(fixture), len(delayed))
            mismatches = benchmark.sql("""
                SELECT count(*) FROM payout_items
                WHERE toss_payout_id IS DISTINCT FROM 'p-' || replace(ref_payout_id, '-', '');
                """)
            if mismatches != "0":
                raise RuntimeError(f"{mismatches} stored payout IDs cannot be matched to the mock ledger.")
            benchmark.run([*benchmark.compose, "logs", "--no-color", MOCK], log=current / "mock-ledger.log")
            row = {"repeat": repeat, "implementation": mode, "sellers": args.sellers,
                   "injected_timeouts": len(delayed), "unmatched_payout_ids": int(mismatches), **metrics,
                   **verify_and_summarize(current, fixture, delayed_ids, args.read_timeout_ms)}
            by_mode[mode] = row
            runs.append(row)
            write_csv(directory / "runs.csv", runs)
        before, after = (by_mode[name] for name in IMPLEMENTATIONS)
        comparisons.append({
            "repeat": repeat, "workers": args.workers, "injected_timeouts": len(delayed),
            "before_job_ms": before["job_ms"], "after_job_ms": after["job_ms"],
            "before_normal_writer_wait_p95_ms": before["normal_writer_wait_p95_ms"],
            "after_normal_writer_wait_p95_ms": after["normal_writer_wait_p95_ms"],
            "before_normal_items_per_second_during_retry": before["normal_items_per_second_during_retry"],
            "after_normal_items_per_second_during_retry": after["normal_items_per_second_during_retry"],
            "before_duplicate_mock_acceptances": before["duplicate_mock_acceptances"],
            "after_duplicate_mock_acceptances": after["duplicate_mock_acceptances"],
        })
        write_csv(directory / "comparison.csv", comparisons)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--month", required=True, help="Closed settlement month, YYYY-MM.")
    parser.add_argument("--sellers", type=int, default=50000)
    parser.add_argument("--workers", type=int, choices=range(2, 17), default=16)
    parser.add_argument("--timeout-every", type=int, default=100, help="Route every nth prepared batch to the delay endpoint.")
    parser.add_argument("--delay-ms", type=int, default=80)
    parser.add_argument("--read-timeout-ms", type=int, default=5000)
    parser.add_argument("--first-response-ms", type=int, default=6500)
    parser.add_argument("--request-interval-ms", type=int, default=50)
    parser.add_argument("--repeat", type=int, default=2)
    parser.add_argument("--timeout", type=int, default=21600)
    parser.add_argument("--output", type=Path, default=ROOT / "build/settlement-benchmark/job3-timeout")
    args = parser.parse_args()
    if not 2 <= args.timeout_every <= (args.sellers + 99) // 100:
        parser.error("Choose an interval with at least one delayed and one normal payout batch.")
    if not 0 <= args.delay_ms < args.read_timeout_ms < args.first_response_ms:
        parser.error("Require normal delay < client read timeout < injected first response delay.")
    if args.request_interval_ms < 0 or min(args.repeat, args.timeout) < 1:
        parser.error("Require a nonnegative interval and positive repeat and timeout.")
    try:
        month = date.fromisoformat(f"{args.month}-01")
        if month >= datetime.now(ZoneInfo("Asia/Seoul")).date().replace(day=1):
            parser.error("Choose a closed settlement month.")
    except ValueError:
        parser.error("Use --month YYYY-MM.")

    tag = uuid4().hex[:12]
    directory = args.output.resolve() / f"{datetime.now(timezone.utc):%Y%m%dT%H%M%SZ}-{tag}"
    directory.mkdir(parents=True)
    benchmark = job3_benchmark(f"jabaclass-benchmark-job3-timeout-{tag}", args.timeout, args.delay_ms)
    benchmark.env.update(BENCH_PAYOUT_MOCK_PROFILES="payout-benchmark,payout-benchmark-timeout",
                         BENCH_PAYOUT_FIRST_DELAY_MS=str(args.first_response_ms))
    print(f"Results: {directory}\nDocker project: {benchmark.project}", flush=True)
    save_json(directory / "manifest.json", {**vars(args), "output": str(directory), "implementations": IMPLEMENTATIONS})
    try:
        run_comparison(benchmark, directory, args, args.month)
    except (ValueError, RuntimeError, OSError, subprocess.SubprocessError, KeyboardInterrupt) as error:
        (directory / "error.txt").write_text(f"{type(error).__name__}: {error}\n", encoding="utf-8")
        benchmark.save_failure_logs(directory, batch_artifact="job3")
        print(f"Stopped. See {directory / 'error.txt'}", file=sys.stderr)
        return 1
    finally:
        benchmark.cleanup(directory, keep_db=False, remove_images=False)
    return 0


if __name__ == "__main__":
    install_shutdown_handlers()
    sys.exit(main())

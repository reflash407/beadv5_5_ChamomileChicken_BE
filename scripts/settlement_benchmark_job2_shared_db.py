#!/usr/bin/env python3
"""Measure the impact of Job 2 on seller reports, settlement ingestion, and payout webhooks."""

import argparse
import base64
import hashlib
import hmac
from contextlib import contextmanager, nullcontext
from datetime import date, datetime, timedelta, timezone
import json
from math import ceil
import os
from pathlib import Path
import re
from shutil import copyfile
import signal
import subprocess
from threading import Event, Thread
import time
from urllib.parse import urlencode
from urllib.request import Request
from uuid import UUID, uuid4

from settlement_benchmark_job1 import Benchmark, expected_counts, save_json
from settlement_benchmark_job2 import (
    AGGREGATION_STEP,
    REDIS_AGGREGATION_STEP,
    REDIS_CALCULATION_CHUNK_SIZE,
    REDIS_PERSISTENCE_CHUNK_SIZE,
    REDIS_PERSISTENCE_STEP,
    SNAPSHOT,
    SUM_COMPARISON_PROFILE,
    check_steps,
    classify_query,
    log_steps,
    prepare,
    redis_info,
    redis_statistics,
    stage_totals,
    start_redis,
    sum_query_count,
)
from settlement_benchmark_report import compare_snapshots, write_csv
from settlement_job2_impact_report import (
    ACQUIRE_BUCKET_MS, compare_with_idle, parse_timestamp, summarize_api, summarize_database,
    summarize_pool, summarize_webhooks,
)
from settlement_benchmark_seed import ROOT, add_distribution_arguments, build_plan


PROFILE = "benchmark-job2-shared-db"
API_PATH = "/api/v1/dev/settlements/benchmark/job2"
SUM_GROUP_SIZE = 500
RATE_LIMITED_SUFFIX = "-rate-limited"
JSON_FEE_SUFFIX = "-json-fees"
ENDPOINTS = ("statistics", "targetEvents", "payoutWebhooks")
K6_SCRIPT = ROOT / "scripts" / "settlement_job2_traffic.js"
REPLAY_TARGET_SEQUENCE = 2_147_483_647

POOL_METRICS = {
    "hikaricp_connections_usage_seconds_sum": "usage_seconds",
    "hikaricp_connections_usage_seconds_count": "usage_count",
    "hikaricp_connections_active": "active",
    "hikaricp_connections_pending": "pending",
    "hikaricp_connections_max": "max",
    "hikaricp_connections_timeout_total": "timeouts",
    "hikaricp_connections_acquire_seconds_count": "acquire_count",
    "hikaricp_connections_acquire_seconds_sum": "acquire_seconds",
}


def arguments():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--month", default="26-06")
    parser.add_argument("--rows", type=int, default=10_000_000)
    parser.add_argument("--previous-rows", type=int, default=1_250_000)
    parser.add_argument("--stats-sellers", type=int, default=2000)
    parser.add_argument("--stats-rps", type=int, nargs="+", default=[30],
                        help="Statistics requests started evenly per second, per comparison tier.")
    parser.add_argument("--large-seller-every", type=int, default=5,
                        help="Send one in this many report requests to a high-volume seller.")
    parser.add_argument("--target-rps", type=int, default=10)
    parser.add_argument("--webhook-rps", type=int, default=5)
    parser.add_argument("--webhook-fixtures", type=int,
                        help="Number of distinct payouts to seed for traffic, independent of batch duration.")
    parser.add_argument("--api-pool-size", type=int, default=10, help="Settlement API Hikari maximum pool size.")
    parser.add_argument("--api-deadline-ms", type=int, default=5000,
                        help="Count requests exceeding this budget without cancelling them.")
    parser.add_argument("--acquire-timeout-ms", type=int, default=5000,
                        help="API Hikari connection checkout timeout, identical in every mode.")
    parser.add_argument("--max-wal-size-gib", type=int, default=4,
                        help="PostgreSQL max_wal_size in GiB for every mode (default: 4).")
    parser.add_argument("--request-timeout-seconds", type=int, default=60,
                        help="Timeout for a single k6 HTTP request, shared across all modes.")
    parser.add_argument("--idle-seconds", type=int, default=60,
                        help="Measurement length for each case without a batch job.")
    parser.add_argument("--warmup-seconds", type=int, default=5)
    parser.add_argument("--cooldown-seconds", type=int, default=0,
                        help="Pause after resetting PostgreSQL before starting each measurement case.")
    parser.add_argument("--seed-timeout", type=int, default=0,
                        help="Timeout in seconds for the seed HTTP response; 0 waits without a timeout.")
    parser.add_argument("--repeat", type=int, default=1)
    parser.add_argument("--redis-delay-ms", type=int, default=1)
    parser.add_argument("--redis-implementation", nargs="+",
                        choices=("bitfield-range", "bitfield-fee-range", "bitfield-fee-scan",
                                 "bitfield-fee-scan-ordered"),
                        default=("bitfield-fee-range",),
                        help="Redis layouts to run against the same database seed and traffic.")
    parser.add_argument("--compare-redis-write-rate", type=int, default=0,
                        help="Also run each Redis layout with this settlement rows/second limit (0 disables).")
    parser.add_argument("--compare-json-fee-storage", action="store_true",
                        help="Also run each Redis layout with fee documents in the settlement row.")
    parser.add_argument("--skip-postgresql", action="store_true",
                        help="Compare Redis layouts and the idle baseline without running the SQL batch.")
    parser.add_argument("--skip-idle", action="store_true",
                        help="Only measure Job 2 cases when a no-batch reference already exists.")
    parser.add_argument("--index-layout", choices=("current", "consolidated", "optimized"), default="current")
    parser.add_argument("--k6-image", default="grafana/k6:0.57.0")
    parser.add_argument("--output", type=Path, default=ROOT / "build" / "settlement-benchmark" / "job2-shared-db")
    parser.add_argument("--dry-run", action="store_true")
    add_distribution_arguments(parser)
    parser.set_defaults(sellers=1_000_000)
    args = parser.parse_args()

    positive = (args.rows, args.previous_rows, args.stats_sellers, args.api_pool_size, *args.stats_rps,
                args.idle_seconds, args.request_timeout_seconds, args.repeat, args.large_seller_every)
    nonnegative = (args.target_rps, args.webhook_rps, args.warmup_seconds, args.cooldown_seconds,
                   args.redis_delay_ms, args.seed_timeout)
    if min(positive) < 1 or min(nonnegative) < 0 or args.stats_sellers > args.sellers:
        parser.error("Check seller counts, request rates, timeout, and durations.")
    if args.max_wal_size_gib < 1:
        parser.error("PostgreSQL max_wal_size must be at least 1 GiB.")
    if args.compare_redis_write_rate < 0:
        parser.error("Redis persistence write rate cannot be negative.")
    if args.webhook_fixtures is not None and args.webhook_fixtures < 1:
        parser.error("--webhook-fixtures must be positive.")
    if not 0 < args.api_deadline_ms < args.request_timeout_seconds * 1000 or args.acquire_timeout_ms < 250:
        parser.error("Use a deadline below the HTTP timeout and a pool timeout >= 250 ms.")
    if len(set(args.stats_rps)) != len(args.stats_rps):
        parser.error("Statistics request rates must be unique.")
    if len(set(args.redis_implementation)) != len(args.redis_implementation):
        parser.error("Redis implementations must be unique.")
    return parser, args


def fixture_plan(args):
    seed = argparse.Namespace(**dict(vars(args), rows_per_month=args.rows))
    plan = build_plan(seed)
    # Same fixed mock endpoint/key that we pass to the dedicated worker.
    identity = b"http://toss-payout-mock:9006/v2/payouts\nmock_payout_key"
    plan["shared_db_provider_scope"] = str(UUID(bytes=hashlib.md5(identity).digest(), version=3))
    plan["shared_db_stats_sellers"] = args.stats_sellers
    historical_sellers = args.sellers - plan["new_seller_count"]
    webhook_fixtures = args.webhook_fixtures or min(100_000, historical_sellers // 2)
    if args.webhook_rps and not 1 <= webhook_fixtures < historical_sellers:
        raise ValueError("Provide a positive --webhook-fixtures count below the number of historical sellers.")
    # The first payout is reserved for preflight. Traffic consumes the rest.
    plan["shared_db_webhook_fixtures"] = webhook_fixtures + 1 if args.webhook_rps else 0
    month = date.fromisoformat(plan["target_month"])
    through = month - timedelta(days=1)
    first_month = through.year * 12 + through.month - 3
    year, month_index = divmod(first_month, 12)
    report_parameters = urlencode({
        "period": "DAY", "from": date(year, month_index + 1, 1).isoformat(),
        "to": through.isoformat(), "page": 0, "size": 20,
    })
    traffic = {
        "webhookPath": "/api/v1/settlements/webhooks/toss-payout",
        "reportPath": f"/api/v1/settlements/me/report?{report_parameters}",
        "requestTimeoutSeconds": args.request_timeout_seconds,
        "statisticsLargeSellerEvery": args.large_seller_every,
        "rates": dict(zip(ENDPOINTS, (args.stats_rps[0], args.target_rps, args.webhook_rps))),
        "through": (month - timedelta(days=1)).isoformat(),
        "occurredOn": (month.replace(day=28) + timedelta(days=4)).replace(day=1).isoformat(),
    }
    return plan, traffic


def load_fixture(benchmark, plan, traffic):
    fixture = json.loads(benchmark.sql("""
        SELECT json_build_object(
            'sellers', (
                SELECT coalesce(json_agg(json_build_object('id', seller_id,
                    'productId', md5('benchmark-job2:class:' || seller_id || ':1')::uuid,
                    'tier', seller_tier) ORDER BY seller_id), '[]'::json)
                FROM benchmark_job2_stats_sellers
            ),
            'payoutItems', (
                SELECT coalesce(json_agg(json_build_object('item', p.id,
                    'id', replace(p.id::text, '-', ''), 'refPayoutId', p.ref_payout_id,
                    'destination', p.destination, 'payoutDate', p.expected_payout_date,
                    'amount', json_build_object('currency', p.currency, 'value', p.amount),
                    'status', 'COMPLETED') ORDER BY p.id), '[]'::json)
                FROM payout_items p
                JOIN payout_batches b ON b.id = p.batch_id
                WHERE b.provider_scope = :'scope'
            )
        );
        """, scope=plan["shared_db_provider_scope"]))
    if len(fixture["sellers"]) != plan["shared_db_stats_sellers"]:
        raise ValueError("The statistics fixture does not contain the requested sellers.")
    cohorts = {seller["tier"] for seller in fixture["sellers"]}
    if "large" not in cohorts or (len(fixture["sellers"]) > 1 and cohorts == {"large"}):
        raise ValueError("The seller report fixture is missing a requested traffic cohort.")
    if len(fixture["payoutItems"]) != plan["shared_db_webhook_fixtures"]:
        raise ValueError("The webhook fixture does not contain the expected payout IDs.")
    fixture["payoutItems"] = [signed_webhook(item) for item in fixture["payoutItems"]]
    return {**traffic, **fixture}


def signed_webhook(payout):
    item = payout.pop("item")
    when = datetime.now(timezone.utc).isoformat()
    body = json.dumps({"eventType": "payout.changed", "eventId": f"{PROFILE}:{item}", "createdAt": when,
                       "entityBody": payout}, separators=(",", ":"))
    digest = hmac.digest(b"benchmark-local-webhook-signature", (body + ":" + when).encode(), "sha256")
    return {"item": item, "body": body, "headers": {
        "Content-Type": "application/json", "tosspayments-webhook-transmission-time": when,
        "tosspayments-webhook-signature": "v1:" + base64.b64encode(digest).decode(),
    }}


def request(benchmark, path, method="GET"):
    base_url = benchmark.seed_url.split("/api/", 1)[0] + API_PATH
    with benchmark.api.open(Request(base_url + path, method=method), timeout=10) as response:
        status = response.status
        body = response.read()
    if status != (200 if method == "GET" else 204):
        raise ValueError(f"Unexpected HTTP status {status} for {path}.")
    return json.loads(body) if body else None


def verify_statistics(benchmark, seller, fixture):
    base_url = benchmark.seed_url.split("/api/v1/dev/")[0]
    report_request = Request(base_url + fixture["reportPath"], headers={"X-User-Id": seller["id"]})
    with benchmark.api.open(report_request, timeout=30) as response:
        report = json.load(response)
    summary = report["summary"]
    if report["calculatedThrough"] != fixture["through"] or not report["rows"]:
        raise ValueError("No completed report data for the seeded three-month interval.")
    if summary["paymentCount"] <= 0 or summary["refundCount"] <= 0:
        raise ValueError("Expected both historical payment and refund transactions.")
    classes = benchmark.sql("""
        SELECT count(DISTINCT product_id) FROM settlement_targets
        WHERE seller_id = :'seller' AND target_type = 'PAYMENT'
          AND settlement_month BETWEEN :'first_month' AND :'last_month'
          AND occurred_at >= (:'first_day'::date::timestamp AT TIME ZONE 'Asia/Seoul' AT TIME ZONE 'UTC')
          AND occurred_at < ((:'last_day'::date + 1)::timestamp AT TIME ZONE 'Asia/Seoul' AT TIME ZONE 'UTC');
        """, seller=seller["id"], first_month=report["from"][:7], last_month=report["to"][:7],
        first_day=report["from"], last_day=report["to"])
    if summary["sellingClassCount"] != int(classes):
        raise ValueError("Distinct selling classes in the period differ from the seeded payments.")
    if summary["calculationCompletedCount"] != summary["paymentCount"] + summary["refundCount"]:
        raise ValueError("The preflight report contains uncalculated fixture transactions.")
    if len(report["rows"]) != min(20, report["page"]["totalPeriods"]):
        raise ValueError("The report did not return the first page of the expected daily groups.")


def verify_fee_statements(benchmark, directory, month, *, json_fees=False):
    if json_fees:
        actual_statement_query = """
            SELECT s.id AS settlement_id, line."rateMicros" AS rate_micros,
                   line.base AS base_amount, line.fee AS fee_amount, line.count AS transaction_count
            FROM settlements s
            CROSS JOIN LATERAL jsonb_to_recordset(s.fee_statement_lines)
                AS line("rateMicros" bigint, base numeric, fee numeric, count bigint)
            WHERE s.settlement_month = :'month'
            """
    else:
        actual_statement_query = """
            SELECT f.settlement_id, f.rate_micros, f.base_amount, f.fee_amount, f.transaction_count
            FROM settlement_fee_statements f JOIN settlements s ON s.id = f.settlement_id
            WHERE s.settlement_month = :'month'
            """
    fee_rows, expected_rows, differences = map(int, benchmark.sql(f"""
        WITH actual AS (
            {actual_statement_query}
        ), compared AS (
            SELECT e.settlement_id AS expected_id, a.settlement_id AS actual_id,
                   (e.base_amount, e.fee_amount, e.transaction_count) IS DISTINCT FROM
                   (a.base_amount, a.fee_amount, a.transaction_count) AS differs
            FROM benchmark_job2_expected_fees e
            FULL JOIN actual a USING (settlement_id, rate_micros)
        )
        SELECT count(actual_id), (SELECT count(*) FROM benchmark_job2_expected_fees), count(*) FILTER (
            WHERE expected_id IS NULL OR actual_id IS NULL OR differs
        ) FROM compared;
        """, month=month).split("|"))
    save_json(directory / "fee-verification.json", {
        "storage": "jsonb" if json_fees else "table",
        "rows": fee_rows, "expected_rows": expected_rows, "mismatches": differences,
    })
    if differences or not fee_rows or fee_rows != expected_rows:
        raise ValueError(f"Fee statement verification failed. See {directory / 'fee-verification.json'}.")
    return fee_rows


def verify_endpoints(benchmark, fixture):
    seller = fixture["sellers"][0]
    large_seller = next((sample for sample in fixture["sellers"] if sample["tier"] == "large"), seller)
    verify_statistics(benchmark, large_seller, fixture)

    if fixture["rates"]["targetEvents"]:
        for kind, sequence in (("payment", REPLAY_TARGET_SEQUENCE), ("refund", REPLAY_TARGET_SEQUENCE + 1)):
            query = urlencode({"sellerId": seller["id"], "productId": seller["productId"],
                               "sequence": sequence, "occurredOn": fixture["occurredOn"],
                               "refund": str(kind == "refund").lower()})
            for _ in range(2):
                request(benchmark, f"/target-events?{query}", "POST")
            if benchmark.sql("""
                SELECT count(*) FROM settlement_targets
                WHERE source_operation_id = :'operation' AND target_type = :'kind'
                  AND calculation_status = 'PENDING';
                """, operation=f"{PROFILE}:{kind}:{sequence}", kind=kind.upper()) != "1":
                raise ValueError(f"Repeated {kind} event did not resolve to one persisted row.")

    if fixture["payoutItems"]:
        hook = fixture["payoutItems"].pop(0)
        payout_item = hook["item"]
        url = benchmark.seed_url.split("/api/", 1)[0] + fixture["webhookPath"]
        for _ in range(2):
            with benchmark.api.open(Request(url, data=hook["body"].encode(), headers=hook["headers"]), timeout=10) as response:
                if response.status != 200:
                    raise ValueError(f"Webhook preflight returned HTTP {response.status}.")
        deadline = time.monotonic() + 60
        while time.monotonic() < deadline:
            status = benchmark.sql("""
                SELECT p.status || ':' || s.status || ':' || (i.processed_at IS NOT NULL)::text
                FROM payout_items p
                JOIN settlements s ON s.id = p.settlement_id
                JOIN payout_webhook_inbox i ON i.event_id = :'event_id'
                WHERE p.id = :'item'::uuid;
                """, item=payout_item, event_id=f"{PROFILE}:{payout_item}")
            if status == "SUCCEEDED:COMPLETED:true":
                break
            time.sleep(0.1)
        else:
            raise ValueError("The simulated webhook did not complete the payout and settlement.")


def scrape_pool(benchmark):
    endpoint = benchmark.seed_url.split("/api/", 1)[0] + "/actuator/prometheus"
    started = time.time()
    with benchmark.api.open(Request(endpoint), timeout=2) as response:
        lines = response.read().decode("utf-8").splitlines()
    sample = {"time": (started + time.time()) / 2}
    for line in lines:
        if not line.startswith("hikaricp_") or 'pool="settlement-benchmark"' not in line:
            continue
        name, value = line.rsplit(maxsplit=1)
        field = POOL_METRICS.get(name.split("{", 1)[0])
        if field:
            sample[field] = float(value)
        if name.startswith("hikaricp_connections_acquire_seconds_bucket{"):
            bound = re.search(r'\ble="([\d.]+)"', name)
            if bound:
                milliseconds = round(float(bound[1]) * 1000)
                if milliseconds in ACQUIRE_BUCKET_MS:
                    sample[f"acquire_le_{milliseconds}ms"] = float(value)
    required = {*POOL_METRICS.values(), *(f"acquire_le_{ms}ms" for ms in ACQUIRE_BUCKET_MS)}
    missing = required - sample.keys()
    if missing:
        raise ValueError(f"Missing Hikari metrics: {', '.join(sorted(missing))}")
    return sample


def scrape_database(benchmark):
    # Connect to the administrative database so probe transactions do not inflate the target's TPS.
    sample = json.loads(benchmark.sql("""
        WITH monitored_queries AS (
            SELECT calls, shared_blks_read, blk_read_time, total_exec_time,
                   ltrim(lower(query)) AS sql
            FROM pg_stat_statements
            WHERE dbid = (SELECT oid FROM pg_database WHERE datname = 'settlement_benchmark')
        ), sum_workload AS (
            SELECT coalesce(sum(calls), 0) AS calls,
                   coalesce(sum(shared_blks_read), 0) AS blocks_read,
                   coalesce(sum(blk_read_time), 0) AS block_read_ms
            FROM monitored_queries WHERE sql LIKE 'select c.settlement_id, sum(%'
        ), report_workload AS (
            SELECT coalesce(sum(calls), 0) AS calls, coalesce(sum(total_exec_time), 0) AS exec_ms
            FROM monitored_queries WHERE sql LIKE '/* seller_settlement_report grouped_report %'
        )
        SELECT json_build_object(
            'time', extract(epoch FROM clock_timestamp()),
            'cpu_usec', substring(pg_read_file('/sys/fs/cgroup/cpu.stat', 0, 4096, true)
                 from 'usage_usec ([0-9]+)')::bigint,
            'xact_commit', d.xact_commit, 'xact_rollback', d.xact_rollback,
            'blocks_read', d.blks_read, 'blocks_hit', d.blks_hit, 'block_read_ms', d.blk_read_time,
            'sum_calls', w.calls, 'sum_blocks_read', w.blocks_read, 'sum_block_read_ms', w.block_read_ms,
            'report_calls', r.calls, 'report_exec_ms', r.exec_ms,
            'template_vacuum_workers', (
                SELECT count(*) FROM pg_stat_progress_vacuum WHERE datname = 'settlement_benchmark_prepared'
            ),
            'database_vacuum_workers', (
                SELECT count(*) FROM pg_stat_progress_vacuum WHERE datname = 'settlement_benchmark'
            ),
            'active_sessions', count(*) FILTER (WHERE a.state = 'active'),
            'io_waiting_sessions', count(*) FILTER (WHERE a.state = 'active' AND a.wait_event_type = 'IO'),
            'active_sum_sessions', count(*) FILTER (
                WHERE a.state = 'active' AND ltrim(lower(a.query)) LIKE 'select c.settlement_id, sum(%'
            )
        )
        FROM pg_stat_database d
        CROSS JOIN sum_workload w CROSS JOIN report_workload r
        LEFT JOIN pg_stat_activity a ON a.datid = d.datid AND a.backend_type = 'client backend'
        WHERE d.datname = 'settlement_benchmark'
        GROUP BY d.datid, d.xact_commit, d.xact_rollback, d.blks_read, d.blks_hit, d.blk_read_time,
                 w.calls, w.blocks_read, w.block_read_ms, r.calls, r.exec_ms;
        """, database="postgres"))
    if sample["cpu_usec"] is None:
        sample.pop("cpu_usec")
    return sample


@contextmanager
def sample_metrics(scrape, directory, name, interval):
    samples = [scrape()]
    errors = []
    stop = Event()

    def collect():
        try:
            samples.append(scrape())
        except (OSError, RuntimeError, ValueError, subprocess.SubprocessError) as error:
            errors.append(str(error))

    def poll():
        while not stop.wait(interval):
            collect()

    poller = Thread(target=poll, daemon=True)
    poller.start()
    try:
        yield samples[0]
    finally:
        stop.set()
        poller.join()
        collect()
        save_json(directory / f"{name}-scrape-errors.json", errors)
        write_csv(directory / f"{name}-samples.csv", samples)


def webhook_rows(benchmark):
    return json.loads(benchmark.sql("""
        SELECT coalesce(json_agg(json_build_object(
            'event_id', i.event_id, 'received_at', extract(epoch FROM i.received_at),
            'processed_at', extract(epoch FROM i.processed_at), 'error', i.last_error_code,
            'applied', coalesce(i.processed_at IS NOT NULL AND i.last_error_code IS NULL
                       AND p.status = 'SUCCEEDED' AND s.status = 'COMPLETED', false)
        ) ORDER BY i.received_at), '[]'::json)
        FROM payout_webhook_inbox i
        LEFT JOIN payout_items p ON p.id = substring(i.event_id FROM length(:'prefix') + 1)::uuid
        LEFT JOIN settlements s ON s.id = p.settlement_id
        WHERE starts_with(i.event_id, :'prefix');
        """, prefix=PROFILE + ":"))


def wait_for_traffic(process, directory):
    config = json.loads((directory / "traffic.json").read_text())
    required = [f"job2-load-start-{endpoint}" for endpoint, rate in config["rates"].items() if rate]
    deadline = time.monotonic() + 90
    while time.monotonic() < deadline:
        if process.poll() is not None:
            raise RuntimeError("k6 exited before sending requests. See k6.log.")
        output = (directory / "k6.log").read_text(errors="replace")
        if all(marker in output for marker in required):
            return
        time.sleep(0.25)
    raise TimeoutError("Some k6 scenarios never started. See k6.log.")


@contextmanager
def k6_traffic(benchmark, directory, image):
    container = f"{benchmark.project}-traffic"
    command = [
        "docker", "run", "--rm", "--name", container, "--network", f"{benchmark.project}_default",
        "--user", f"{os.getuid()}:{os.getgid()}",
        "-v", f"{directory.parent / K6_SCRIPT.name}:/test/traffic.js:ro",
        "-v", f"{directory}:/input", image, "run", "--quiet",
        "--out", "json=/input/k6.json.gz", "/test/traffic.js",
    ]
    with (directory / "k6.log").open("w", encoding="utf-8") as log:
        with subprocess.Popen(command, cwd=ROOT, stdout=log, stderr=subprocess.STDOUT) as process:
            try:
                wait_for_traffic(process, directory)
                yield
                if process.poll() is not None:
                    raise RuntimeError("k6 ended before measurement and request collection completed. "
                                       "See k6.log. If payouts were exhausted, increase --webhook-fixtures.")
            finally:
                if process.poll() is None:
                    try:
                        benchmark.run(["docker", "stop", "--time", "15", container], timeout=25)
                    except (RuntimeError, subprocess.SubprocessError):
                        process.terminate()
                        raise
                    finally:
                        try:
                            process.wait(timeout=10)
                        except subprocess.TimeoutExpired:
                            process.kill()


def job_window(benchmark, run_id):
    fields = benchmark.sql("""
        SELECT extract(epoch FROM (e.start_time AT TIME ZONE 'Asia/Seoul')),
               extract(epoch FROM (e.end_time AT TIME ZONE 'Asia/Seoul'))
        FROM batch_job_execution e
        JOIN batch_job_execution_params p ON p.job_execution_id = e.job_execution_id
        WHERE p.parameter_name = 'runId' AND p.parameter_value = :'run_id';
        """, run_id=run_id).split("|")
    if len(fields) != 2:
        raise ValueError("Could not read the Spring Batch execution interval.")
    return tuple(map(float, fields))


def classify_sql(query):
    sql = " ".join(query.lower().split())
    if sql.startswith("/* seller_settlement_report grouped_report "):
        return "seller_statistics"
    if sql.startswith("/* seller_settlement_report "):
        return "seller_statistics_metadata"
    if re.search(r"\b(payout_webhook_inbox|payout_items|payout_batches)\b", sql):
        return "payout_webhook"
    if sql.startswith("update settlements") and "transferred_at" in sql:
        return "payout_webhook"
    if re.search(r"\bsettlement_targets\b", sql):
        return "target_event_ingestion"
    return classify_query(query)


def database_metrics(benchmark, directory, before):
    after = benchmark.read_sql(SNAPSHOT)
    save_json(directory / "db-after.json", after)
    changes, statements = compare_snapshots(before, after, classify=classify_sql)
    groups = stage_totals(statements)
    save_json(directory / "db-deltas.json", changes)
    if statements:
        write_csv(directory / "db-statements.csv", statements)
        write_csv(directory / "db-sql-stages.csv", [
            {"stage": stage, **values} for stage, values in groups.items()
        ])
    return after, changes, groups


def run_case(benchmark, plan, traffic, args, mode, directory):
    benchmark.sql("""
        DROP DATABASE IF EXISTS settlement_benchmark;
        CREATE DATABASE settlement_benchmark TEMPLATE settlement_benchmark_prepared STRATEGY FILE_COPY;
        """, database="postgres")
    references_ready = benchmark.sql("""
        SELECT EXISTS (SELECT FROM benchmark_job2_expected_fees)
           AND EXISTS (SELECT FROM benchmark_job2_expected);
        """)
    if references_ready != "t":
        raise ValueError("The shared-DB seed is missing monthly totals or fee statement reference rows.")
    benchmark.reset_postgres_for_measurement(directory, cooldown_seconds=args.cooldown_seconds)
    benchmark.start_services(directory / "docker-api-up.log")
    benchmark.refresh_api_address()
    with inbox_worker(benchmark, directory) if args.webhook_rps else nullcontext():
        result = measure(benchmark, plan, traffic, args, mode, directory)
    since = datetime.fromtimestamp(result["window_start"] - args.warmup_seconds, timezone.utc).isoformat()
    benchmark.run([*benchmark.compose, "logs", "--no-color", "--timestamps", "--since", since,
                   "settlement", "settlement-db"], log=directory / "api-and-db.log")
    benchmark.stop_app(directory / "docker-api-stop.log")
    return result


@contextmanager
def inbox_worker(benchmark, directory):
    name = benchmark.project + "-inbox-worker"
    benchmark.run([*benchmark.compose, "run", "--detach", "--no-deps", "--name", name, "settlement-batch",
                   "--spring.profiles.active=dev,benchmark-job2-inbox-worker",
                   "--clients.payout.base-url=http://toss-payout-mock:9006", "--clients.payout.api-key=mock_payout_key"])
    try:
        yield
        if benchmark.run(["docker", "inspect", "-f", "{{.State.Running}}", name]) != "true":
            raise RuntimeError("Inbox worker exited during the measurement.")
    finally:
        try:
            benchmark.run(["docker", "logs", name], log=directory / "inbox-worker.log")
        finally:
            benchmark.run(["docker", "rm", "--force", "--volumes", name])


def measure(benchmark, plan, traffic, args, mode, directory):
    fixture = load_fixture(benchmark, plan, traffic)
    verify_endpoints(benchmark, fixture)
    save_json(directory / "sellers.json", fixture.pop("sellers"))
    save_json(directory / "payouts.json", fixture.pop("payoutItems"))
    save_json(directory / "traffic.json", fixture)

    use_redis = mode.startswith("redis-")
    json_fees = mode.endswith(JSON_FEE_SUFFIX)
    write_rate = args.compare_redis_write_rate if mode.endswith(RATE_LIMITED_SUFFIX) else 0
    batch = None
    redis_services = ()
    if use_redis:
        layout = mode.removeprefix("redis-lua-").removesuffix(RATE_LIMITED_SUFFIX).removesuffix(JSON_FEE_SUFFIX)
        benchmark.env.update(
            BENCH_SETTLEMENT_BATCH_PROFILES="dev,redis-aggregation",
            BENCH_AGGREGATE_REDIS_IMPLEMENTATION=layout,
            BENCH_SETTLEMENT_REDIS_HOST="settlement-redis",
        )
        redis_services, network = start_redis(benchmark, directory, args.redis_delay_ms)
        redis_before = redis_info(benchmark)
        save_json(directory / "redis-network.json", network)
    else:
        benchmark.env["BENCH_SETTLEMENT_BATCH_PROFILES"] = f"dev,{SUM_COMPARISON_PROFILE}"

    print(f"  {mode}: starting k6 against the settlement API", flush=True)
    with (
        k6_traffic(benchmark, directory, args.k6_image),
        sample_metrics(lambda: scrape_pool(benchmark), directory, "hikari", 0.25) as pool,
        sample_metrics(lambda: scrape_database(benchmark), directory, "pg-database", 1.0),
    ):
        if pool["max"] != args.api_pool_size:
            raise ValueError(f"Expected API Hikari max {args.api_pool_size}, found {pool['max']}.")
        time.sleep(args.warmup_seconds)
        benchmark.capture_db_resources(directory / "db-cgroup-before.txt")
        before = benchmark.read_sql(SNAPSHOT)
        save_json(directory / "db-before.json", before)
        if before["max_wal_size_bytes"] != benchmark.max_wal_size_gib * 1024**3:
            raise ValueError("PostgreSQL max_wal_size differs from the requested value. See db-before.json.")
        start = time.time()
        if mode == "idle":
            time.sleep(args.idle_seconds)
        else:
            batch, _ = benchmark.run_batch_job(
                plan["target_month"][:7], directory,
                command="aggregate-redis" if use_redis else "aggregate",
                job_name="settlementRedisAggregationJob" if use_redis else "settlementAggregationJob",
                artifact="job2",
                arguments=((
                    f"--settlement.batch.aggregate.redis-batch-size={REDIS_CALCULATION_CHUNK_SIZE}",
                    f"--settlement.batch.aggregate.redis-save-size={REDIS_PERSISTENCE_CHUNK_SIZE}",
                    f"--settlement.batch.aggregate.redis-save-rows-per-second={write_rate}",
                    f"--settlement.batch.aggregate.fee-storage={'json' if json_fees else 'table'}",
                ) if use_redis else (f"--settlement.benchmark.aggregate.sum-group-size={SUM_GROUP_SIZE}",)),
            )
        end = time.time()
        after, changes, groups = database_metrics(benchmark, directory, before)
        benchmark.capture_db_resources(directory / "db-cgroup-after.txt")

        # Keep arrivals steady until requests started at the end of the measured window have finished.
        time.sleep(fixture["requestTimeoutSeconds"] + 1)

    write_csv(directory / "webhook-inbox.csv", webhook_rows(benchmark))
    batch_start_offset_ms = None
    settlement_updates = groups.get("settlement_update", {})
    fee_inserts = groups.get("fee_statement_insert", {})
    if batch:
        job_start, job_end = job_window(benchmark, batch["runId"])
        if not start - 2 <= job_start < job_end <= end + 2:
            raise ValueError("Spring Batch timestamps fall outside the observed process lifetime.")
        # Keep the post-warmup start for API comparisons, including the batch launch period.
        batch_start_offset_ms = round((job_start - start) * 1000)
        end = job_end
        mismatches = benchmark.sql("""
            SELECT count(*) FROM benchmark_job2_expected e
            LEFT JOIN settlements s ON s.id = e.settlement_id
            WHERE s.status IS DISTINCT FROM 'CREATED'
               OR (s.original_amount, s.fee_amount, s.settlement_amount, s.calculation_count)
                  IS DISTINCT FROM (e.gross, e.fee, e.net, e.items);
        """)
        if mismatches != "0":
            raise ValueError(f"{mismatches} monthly settlement results differ from the seed reference.")
        fee_rows = verify_fee_statements(benchmark, directory, plan["target_month"][:7], json_fees=json_fees)
        steps = log_steps(directory, "job2", batch["runId"])
        sellers = plan["seller_count"]
        save_chunks = ceil(sellers / REDIS_PERSISTENCE_CHUNK_SIZE)
        if settlement_updates.get("rows") != sellers or settlement_updates.get("calls") != save_chunks:
            raise ValueError(
                f"Expected {save_chunks} settlement UPDATEs for {sellers} rows. See db-sql-stages.csv."
            )
        if json_fees:
            if fee_inserts.get("calls", 0) or fee_inserts.get("rows", 0):
                raise ValueError("JSONB mode issued unexpected fee statement INSERTs. See db-sql-stages.csv.")
        else:
            if fee_inserts.get("rows") != fee_rows:
                raise ValueError("Fee statement INSERT row count differs from the verified results.")
            if sellers > 1 and fee_inserts.get("calls", 0) >= fee_rows:
                raise ValueError("Expected multi-row fee statement INSERTs. See db-sql-stages.csv.")
        if use_redis:
            rows = sum(expected_counts(plan).values())
            check_steps(steps, rows, ceil(rows / REDIS_CALCULATION_CHUNK_SIZE), REDIS_AGGREGATION_STEP)
            check_steps(steps, sellers, save_chunks, REDIS_PERSISTENCE_STEP)
        else:
            check_steps(steps, sellers, save_chunks, AGGREGATION_STEP)
            expected = sum_query_count(sellers, REDIS_PERSISTENCE_CHUNK_SIZE, SUM_GROUP_SIZE)
            if groups.get("settlement_sum", {}).get("calls") != expected:
                raise ValueError("Unexpected PostgreSQL SUM call count. See db-sql-stages.csv.")

    report_sql = groups.get("seller_statistics", {})
    report_calls = report_sql.get("calls", 0)
    if report_calls == 0:
        raise ValueError("The production seller report SQL was never observed.")
    redis_peak_memory = None
    redis_result_reader_ms = None
    redis_persistence_start = None
    if use_redis:
        redis_result_reader_ms = steps[REDIS_PERSISTENCE_STEP]["readMs"]["total"]
        marker = f"[SETTLEMENT_READER_START] runId={batch['runId']} step={REDIS_PERSISTENCE_STEP} "
        with (directory / "job2.log").open(encoding="utf-8") as log:
            redis_persistence_start = next(
                (parse_timestamp(line.split(maxsplit=1)[0]).timestamp() for line in log if marker in line), None
            )
        if redis_persistence_start is None or not start <= redis_persistence_start < end:
            raise ValueError("Redis persistence reader timestamp is missing or outside the batch window.")
        redis_peak_memory = redis_statistics(redis_before, redis_info(benchmark))["redis_peak_memory_bytes"]
        benchmark.run([*benchmark.compose, "rm", "--stop", "--force", "--volumes", *redis_services],
                      log=directory / "docker-redis-rm.log")

    result = {
        "mode": mode, "directory": str(directory), "window_start": start, "window_end": end,
        "stats_rps": traffic["rates"]["statistics"],
        "seller_report_sql_calls": report_calls,
        "seller_report_blocks_read_per_call": round(report_sql["shared_blks_read"] / report_calls, 2),
        "batch_ms": batch["elapsedMs"] if batch else None,
        "batch_start_offset_ms": batch_start_offset_ms,
        "settlement_update_calls": settlement_updates.get("calls", 0),
        "settlement_update_rows": settlement_updates.get("rows", 0),
        "settlement_update_sql_ms": round(settlement_updates.get("total_exec_time", 0), 2),
        "fee_statement_insert_calls": fee_inserts.get("calls", 0),
        "fee_statement_insert_rows": fee_inserts.get("rows", 0),
        "fee_statement_insert_blocks_read": fee_inserts.get("shared_blks_read", 0),
        "fee_storage": ("jsonb" if json_fees else "table") if batch else None,
        "db_max_wal_size_bytes": before["max_wal_size_bytes"],
        "db_wal_bytes": changes["wal"]["wal_bytes"],
        "db_wal_full_page_images": changes["wal"]["wal_fpi"],
        "db_checkpoints_requested": changes["bgwriter"]["checkpoints_req"],
        "db_checkpoints_timed": changes["bgwriter"]["checkpoints_timed"],
        "db_sql_blocks_read": sum(stage["shared_blks_read"] for stage in groups.values()),
        "db_sql_block_read_ms": round(sum(stage["blk_read_time"] for stage in groups.values()), 2),
        "db_scope_seconds": round(
            (parse_timestamp(after["captured_at"]) - parse_timestamp(before["captured_at"])).total_seconds(), 3
        ),
        "target_inserts": changes["tables"]["settlement_targets"]["n_tup_ins"],
        "webhook_inserts": changes["tables"]["payout_webhook_inbox"]["n_tup_ins"],
        "redis_peak_memory_bytes": redis_peak_memory,
        "redis_result_reader_ms": redis_result_reader_ms,
        "redis_persistence_start": redis_persistence_start,
        "redis_persistence_ms": steps[REDIS_PERSISTENCE_STEP]["elapsedMs"] if use_redis else None,
        "redis_before_first_result_read_ms": steps[REDIS_PERSISTENCE_STEP]["beforeFirstReadMs"] if use_redis else None,
        "redis_write_rate_limit": write_rate if use_redis else None,
        "redis_persistence_rows_per_second": (
            round(settlement_updates["rows"] / (end - redis_persistence_start), 1)
            if redis_persistence_start is not None else None
        ),
    }
    save_json(directory / "measurement.json", result)
    return result


def main():
    parser, args = arguments()
    try:
        plan, traffic = fixture_plan(args)
    except (ValueError, OverflowError) as error:
        parser.error(str(error))

    idle_modes = () if args.skip_idle else ("idle",)
    postgresql_modes = () if args.skip_postgresql else ("postgresql-sum-500",)
    redis_modes = tuple(f"redis-lua-{kind}" for kind in args.redis_implementation)
    limited_modes = tuple(f"{mode}{RATE_LIMITED_SUFFIX}" for mode in redis_modes) if args.compare_redis_write_rate else ()
    json_modes = tuple(f"{mode}{JSON_FEE_SUFFIX}" for mode in redis_modes) if args.compare_json_fee_storage else ()
    modes = (*idle_modes, *postgresql_modes, *redis_modes, *limited_modes, *json_modes)
    manifest = {
        "seed": plan, "traffic": traffic, "modes": modes, "repeat": args.repeat,
        "stats_rps_levels": args.stats_rps,
        "seller_report_query": "GROUPING_SETS",
        "api_hikari_max": args.api_pool_size, "api_hikari_connection_timeout_ms": args.acquire_timeout_ms,
        "api_deadline_ms": args.api_deadline_ms,
        "idle_seconds": args.idle_seconds, "warmup_seconds": args.warmup_seconds,
        "api_window_start": "after_warmup_before_batch_launch",
        "cooldown_seconds": args.cooldown_seconds,
        "seed_timeout_seconds": args.seed_timeout, "seed_strategy": "deferred_indexes",
        "seed_maintenance": "vacuum_freeze_analyze_before_template",
        "sum_group_size": SUM_GROUP_SIZE, "save_chunk_size": REDIS_PERSISTENCE_CHUNK_SIZE,
        "max_wal_size_gib": args.max_wal_size_gib,
        "redis_delay_ms": args.redis_delay_ms, "index_layout": args.index_layout,
        "compare_redis_write_rate": args.compare_redis_write_rate,
        "compare_json_fee_storage": args.compare_json_fee_storage,
        "redis_memory_gib": 1, "k6_image": args.k6_image,
    }
    if args.dry_run:
        print(json.dumps(manifest, indent=2))
        return

    suite = uuid4().hex[:10]
    project = f"jabaclass-benchmark-job2-traffic-{suite}"
    directory = args.output.resolve() / f"{datetime.now(timezone.utc):%Y%m%dT%H%M%SZ}-{suite}"
    directory.mkdir(parents=True)
    copyfile(K6_SCRIPT, directory / K6_SCRIPT.name)
    manifest["project"] = project
    save_json(directory / "manifest.json", manifest)
    print(f"Results: {directory}\nDocker project: {project}", flush=True)

    benchmark = Benchmark(project, chunk_size=1000, timeout=None, max_wal_size_gib=args.max_wal_size_gib)
    benchmark.env.update(
        BENCH_SETTLEMENT_API_PROFILES=f"dev,benchmark-seed,{PROFILE}",
        BENCH_SETTLEMENT_API_POOL_SIZE=str(args.api_pool_size),
        BENCH_JOB2_ACQUIRE_TIMEOUT_MS=str(args.acquire_timeout_ms),
        BENCH_AGGREGATE_CHUNK_SIZE=str(REDIS_PERSISTENCE_CHUNK_SIZE),
        BENCH_SETTLEMENT_BATCH_JAVA_OPTIONS="-Xms512m -Xmx2g -XX:+UseG1GC -Duser.timezone=Asia/Seoul",
        BENCH_SETTLEMENT_REDIS_MEMORY="1g",
    )
    benchmark.compose.extend(("--profile", "redis-aggregation", "--profile", "redis-latency"))
    api_rows = []
    seller_tier_rows = []
    timeline_rows = []
    impact_rows = []
    case_rows = []
    pool_rows = []
    database_rows = []
    webhook_summary_rows = []
    current = directory
    try:
        benchmark.run(["docker", "info", "--format", "{{.Architecture}} {{.NCPU}} {{.MemTotal}}"],
                      log=directory / "docker-host.txt")
        benchmark.run(["docker", "pull", args.k6_image], log=directory / "k6-image.log", timeout=120)
        benchmark.run(["./gradlew", ":service:settlement:benchmarkBootJar"], log=directory / "gradle-build.log")
        benchmark.run([*benchmark.compose, "--profile", "batch", "build", "settlement", "settlement-batch"],
                      log=directory / "docker-build.log")
        current = directory / "prepare"
        current.mkdir()
        prepare(benchmark, plan, current, args.index_layout, seed_timeout=args.seed_timeout, bulk_seed=True,
                verify_json_schema=args.compare_json_fee_storage)
        benchmark.env["BENCH_SETTLEMENT_API_DDL_AUTO"] = "validate"
        benchmark.sql("CREATE EXTENSION IF NOT EXISTS pg_stat_statements;", database="postgres")
        for repetition in range(args.repeat):
            for tier, stats_rps in enumerate(args.stats_rps):
                start = (repetition + tier) % len(modes)
                cases = []
                case_traffic = {**traffic, "rates": {**traffic["rates"], "statistics": stats_rps}}
                for mode in modes[start:] + modes[:start]:
                    current = directory / f"r{repetition + 1}-s{stats_rps}-{mode}"
                    current.mkdir()
                    cases.append(run_case(benchmark, plan, case_traffic, args, mode, current))

                common_seconds = min(case["window_end"] - case["window_start"] for case in cases)
                if common_seconds <= 0:
                    raise ValueError("The shared API measurement interval is empty.")
                print(f"  Repeat {repetition + 1}, statistics {stats_rps} RPS: "
                      f"common API window {common_seconds:.2f}s", flush=True)
                common_api = []
                for case in cases:
                    case_rows.append({"repetition": repetition + 1, **case})
                    windows = {"common": common_seconds, "entire": case["window_end"] - case["window_start"]}
                    seller_rows = []
                    online = summarize_api(case, windows, case_traffic["rates"], args.api_deadline_ms,
                                           seller_rows=seller_rows)
                    seller_tier_rows.extend({"repetition": repetition + 1, **row} for row in seller_rows)
                    for row in online:
                        row["repetition"] = repetition + 1
                        if row["window"] == "interval":
                            timeline_rows.append(row)
                            continue
                        api_rows.append(row)
                        if row["window"] == "common":
                            common_api.append(row)
                    sample_windows = [(label, case, seconds) for label, seconds in windows.items()]
                    if case["redis_persistence_start"] is not None:
                        persistence_case = {**case, "window_start": case["redis_persistence_start"]}
                        persistence_seconds = case["window_end"] - persistence_case["window_start"]
                        persistence_api = summarize_api(
                            persistence_case, {"entire": persistence_seconds},
                            case_traffic["rates"], args.api_deadline_ms,
                        )
                        api_rows.extend(
                            {**row, "repetition": repetition + 1, "window": "redis_persistence"}
                            for row in persistence_api if row["window"] == "entire"
                        )
                        sample_windows.append(("redis_persistence", persistence_case, persistence_seconds))
                    for label, window_case, seconds in sample_windows:
                        identity = {"repetition": repetition + 1, "window": label}
                        pool = summarize_pool(window_case, seconds)
                        database = summarize_database(window_case, seconds)
                        pool_rows.append({**identity, **pool})
                        database_rows.append({**identity, **database})
                        if args.webhook_rps:
                            webhook_summary_rows.append({**identity, **summarize_webhooks(window_case, seconds)})
                if idle_modes:
                    impact_rows.extend(compare_with_idle(common_api))
                    write_csv(directory / "impact-vs-idle.csv", impact_rows)
                write_csv(directory / "api-comparison.csv", api_rows)
                if seller_tier_rows:
                    write_csv(directory / "seller-tier-comparison.csv", seller_tier_rows)
                write_csv(directory / "api-timeline.csv", timeline_rows)
                write_csv(directory / "db-comparison.csv", case_rows)
                write_csv(directory / "hikari-comparison.csv", pool_rows)
                write_csv(directory / "pg-database-comparison.csv", database_rows)
                if webhook_summary_rows:
                    write_csv(directory / "webhook-comparison.csv", webhook_summary_rows)
                report_path = directory / ("impact-vs-idle.csv" if idle_modes else "api-comparison.csv")
                print(f"Report: {report_path}", flush=True)
    except (OSError, RuntimeError, ValueError, subprocess.SubprocessError, KeyboardInterrupt):
        benchmark.save_failure_logs(current, batch_artifact="job2")
        raise
    finally:
        # Another Ctrl-C must not interrupt removal of this run's disposable database.
        previous_handler = signal.signal(signal.SIGINT, signal.SIG_IGN)
        try:
            benchmark.cleanup(current, keep_db=False, remove_images=True)
        except (OSError, RuntimeError, subprocess.SubprocessError) as error:
            print(f"Could not clean up Docker project {project}: {error}", flush=True)
        finally:
            signal.signal(signal.SIGINT, previous_handler)


if __name__ == "__main__":
    main()

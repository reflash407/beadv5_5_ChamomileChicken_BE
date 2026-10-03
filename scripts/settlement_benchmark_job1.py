#!/usr/bin/env python3
"""Run Job 1 on fresh, isolated PostgreSQL databases and preserve benchmark evidence."""

import argparse
from calendar import monthrange
from contextlib import nullcontext
from datetime import datetime, timezone
from hashlib import sha256
from io import BytesIO
import json
import os
from pathlib import Path
import re
from socket import timeout as SocketTimeout
import subprocess
import time
from urllib.error import HTTPError
from urllib.request import ProxyHandler, Request, build_opener
from uuid import uuid4
from zipfile import ZipFile

from settlement_benchmark_report import (
    compare_snapshots, index_comparison_metrics, query_index_footprint, summarize_logs,
    write_csv, write_index_comparison, write_report,
)
from settlement_benchmark_job1_resources import db_io_full_stall_ms, monitor_resources, resource_metrics
from settlement_benchmark_seed import ROOT, add_distribution_arguments, build_plan


SCRIPTS = Path(__file__).resolve().parent
SEED_API_PATH = "/api/v1/dev/settlements/benchmark/seed?prepareHistory=true"
BATCH_RESULT_PREFIX = "[SETTLEMENT_BATCH_RESULT] "
STEPS = {
    "PAYMENT": "settlementPaymentTargetCalculationStep",
    "REFUND": "settlementRefundTargetCalculationStep",
}
INDEX_COMPARISON = ("per-query", "consolidated")
TARGET_INDEX_COMPARISON = ("per-query", "target-only")
UPDATE_WAL_SAMPLE_ROWS = 1000
JOB_NAME = "settlementCalculateJob"
CALCULATION_MODES = {
    "single": (JOB_NAME, None),
    "exact": ("settlementPartitionedCalculateJob", "calculation-partitioned"),
    "time": ("settlementTimeWindowBenchmarkJob", "benchmark-job1-time-reader"),
}
PARTITION_STEPS = {
    kind: (f"settlement{kind.title()}CalculationManagerStep",
           f"settlement{kind.title()}CalculationWorkerStep:partition")
    for kind in STEPS
}
PREPARATION_STEP = "settlementMonthlyPreparationStep"
LEGACY_STEP = "legacySettlementCalculationStep"
JOB_STEPS = (PREPARATION_STEP, LEGACY_STEP, *STEPS.values())


def save_json(path, value):
    path.write_text(json.dumps(value, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")


def file_sha256(path):
    digest = sha256()
    with path.open("rb") as source:
        for block in iter(lambda: source.read(1024 * 1024), b""):
            digest.update(block)
    return digest.hexdigest()


def expected_counts(plan, previous=False):
    payment, refund = ("previous_payments", "previous_refunds") if previous else ("payments_per_month", "refunds_per_month")
    return {kind: plan[key] for kind, key in (("PAYMENT", payment), ("REFUND", refund)) if plan[key] > 0}


def check_rows(checks, plan, completed):
    month = plan["target_month"][:7]
    previous_month = plan["previous_month"][:7]
    counts = expected_counts(plan)
    previous_counts = expected_counts(plan, previous=True)
    eligible = {(row["settlement_month"], row["target_type"]): row["count"] for row in checks["eligible"]}
    expected = {} if completed else {(month, kind): count for kind, count in counts.items()}
    if eligible != expected:
        raise ValueError(f"Reader eligibility mismatch. Expected {expected}, found {eligible}.")

    expected_rows = {}
    for month_key, month_counts in ((previous_month, previous_counts), (month, counts)):
        for kind, count in month_counts.items():
            calculated = count if completed or month_key == previous_month else 0
            expected_row = {
                "targets": count, "pending": count - calculated, "calculated": calculated,
                "on_hold": 0, "invalid": 0, "results": calculated,
                "missing": count - calculated,
                "aggregated": calculated,
            }
            expected_row.update(duplicates=0, invalid_sources=0, inconsistent=0)
            expected_rows[(month_key, kind)] = expected_row
    actual = {(row["settlement_month"], row["target_type"]): {
        key: value for key, value in row.items() if key not in ("settlement_month", "target_type")
    } for row in checks["results"]}
    if actual != expected_rows:
        differences = {
            f"{key[0]} {key[1]}": (expected_rows.get(key), actual.get(key))
            for key in sorted(expected_rows.keys() | actual.keys())
            if expected_rows.get(key) != actual.get(key)
        }
        raise ValueError(f"Target or calculation mismatch (expected, actual): {differences}. See checks JSON.")


def check_seed_profile(profile, plan):
    expected = {
        "seller_count": plan["seller_count"],
        "grade_count": plan["seller_count"],
        "grade_basis_mismatches": 0,
        "promotion_assignment_count": plan["new_seller_count"] + plan["previous_new_seller_count"],
        "payment_count": plan["payments_per_month"],
        "sellers_with_payments": plan["seller_count"],
        "payments_without_grade": 0,
        "payments_before_approval": 0,
        "payments_missing_effective_promotion": 0,
        "refund_count": plan["refunds_per_month"],
        "cross_month_refunds": plan["cross_month_refunds"],
        "invalid_refunds": 0,
        "duplicate_refund_ids": 0,
        "duplicate_cancellation_ids": 0,
    }
    mismatches = {key: (value, profile.get(key)) for key, value in expected.items()
                  if profile.get(key) != value}
    if mismatches:
        raise ValueError(f"Benchmark seed profile mismatch (expected, actual): {mismatches}. See seed-profile.json.")


def check_logs(metrics, counts, sellers, *, mode="single", artifacts="job1.log and steps.json"):
    if mode == "exact":
        check_logs_for_partitions(metrics, counts, sellers, artifacts)
        return
    expected = {
        PREPARATION_STEP: sellers,
        **{name: counts.get(kind, 0) for kind, name in STEPS.items()},
    }
    for name, count in expected.items():
        step = metrics.get(name, {})
        if (step.get("status") != "COMPLETED" or step.get("readCount") != count
                or step.get("writeCount") != count or step.get("chunkReadCount") != count
                or step.get("chunkWriteCount") != count or step.get("rollbacks") != 0
                or step.get("uncommittedChunks") != 0):
            raise ValueError(f"Step and committed chunk logs do not match {name} input. See {artifacts}.")


def check_logs_for_partitions(metrics, counts, sellers, artifacts):
    groups = [(PREPARATION_STEP, [metrics.get(PREPARATION_STEP, {})], sellers)]
    for kind, (_, prefix) in PARTITION_STEPS.items():
        steps = [step for name, step in metrics.items() if name.startswith(prefix)]
        groups.append((kind, steps, counts.get(kind, 0)))

    for name, steps, expected in groups:
        if (not steps or any(step.get("status") != "COMPLETED" or step["rollbacks"] or step["uncommittedChunks"]
                             for step in steps)
                or any(sum(step[key] for step in steps) != expected
                       for key in ("readCount", "writeCount", "chunkReadCount", "chunkWriteCount"))):
            raise ValueError(f"Worker and committed chunk totals do not match {name} input. See {artifacts}.")


def partition_comparison_metrics(result, mode, rows):
    sql = result["sql_by_category"]
    target_update = sql.get("target_update", {})
    planning = {name: sql.get(name, {}).get("exec_ms", 0) for name in (
        "partition_count", "partition_boundary")}
    row = {"job_ms": result["elapsed_ms"], "process_ms": result["process_ms"],
           "rows_per_second": round(1000 * rows / result["elapsed_ms"], 2) if result["elapsed_ms"] else None,
           **{f"{name}_sql_ms": round(elapsed, 3) for name, elapsed in planning.items()},
           "partition_planning_sql_ms": round(sum(planning.values()), 3),
           "target_update_sql_ms": round(target_update.get("exec_ms", 0), 3),
           "target_update_block_read_ms": round(target_update.get("blk_read_ms", 0), 3),
           "target_update_block_write_ms": round(target_update.get("blk_write_ms", 0), 3),
           "target_update_wal_bytes": target_update.get("wal_bytes", 0),
           "target_update_wal_fpi": target_update.get("wal_fpi", 0),
           "cursor_read_sql_ms": round(sql.get("cursor_read", {}).get("exec_ms", 0), 3),
           "wal_bytes_per_row": round(result["wal"]["wal_bytes"] / rows, 2),
           **result["wal"],
           **result["bgwriter"],
           **result["wal_measurement"],
           **result["resource_metrics"]}
    executions = result["step_executions"]
    for kind, single_step in STEPS.items():
        first_worker_ms = workers_created_ms = None
        if mode == "single":
            phase = executions[single_step]
            workers = [phase]
        else:
            manager, prefix = PARTITION_STEPS[kind]
            phase = executions[manager]
            workers = [step for name, step in executions.items() if name.startswith(prefix)]
            first_worker_ms = min(step["started_ms"] for step in workers) - phase["started_ms"]
            workers_created_ms = max(step["created_ms"] for step in workers) - phase["started_ms"]
        prefix = kind.lower()
        writer_timings = [result["steps"][step["name"]]["writeMs"] for step in workers]
        writer_p95 = [timing["p95"] for timing in writer_timings if timing["p95"] is not None]
        strategy = "exact" if len(workers) > 1 else "single"
        reason = "configured-exact-boundaries" if strategy == "exact" else "single-range"
        row.update({f"{prefix}_phase_ms": phase["elapsed_ms"], f"{prefix}_partitions": len(workers),
                    f"{prefix}_to_first_worker_ms": first_worker_ms,
                    f"{prefix}_workers_created_ms": workers_created_ms,
                    f"{prefix}_boundary_mode": strategy, f"{prefix}_boundary_reason": reason,
                    f"{prefix}_min_worker_rows": min(step["read_count"] for step in workers),
                    f"{prefix}_max_worker_rows": max(step["read_count"] for step in workers),
                    f"{prefix}_max_worker_ms": max(step["elapsed_ms"] for step in workers),
                    f"{prefix}_writer_total_ms": round(sum(timing["total"] for timing in writer_timings), 3),
                    f"{prefix}_max_worker_writer_p95_ms": max(writer_p95, default=None)})
    return row


class Benchmark:
    def __init__(self, project, chunk_size, timeout, *, max_wal_size_gib=1):
        self.project = project
        self.compose = [
            "docker", "compose", "--env-file", "/dev/null", "-f", str(ROOT / "docker-compose.benchmark.yml"),
            "--project-name", project,
        ]
        self.app_images = (f"{project}-settlement:latest", f"{project}-settlement-batch:latest")
        self.env = dict(os.environ, COMPOSE_PROFILES="", BENCH_SETTLEMENT_PORT="0",
                        BENCH_SETTLEMENT_DB_PORT="0", BENCH_CALCULATE_CHUNK_SIZE=str(chunk_size),
                        BENCH_SETTLEMENT_API_PROFILES="dev,benchmark-seed",
                        BENCH_SETTLEMENT_BATCH_PROFILES="dev,benchmark-job1",
                        BENCH_SETTLEMENT_BATCH_SCHEMA_MODE="never",
                        BENCH_SETTLEMENT_MAX_WAL_SIZE=f"{max_wal_size_gib}GB")
        self.max_wal_size_gib = max_wal_size_gib
        self.timeout = timeout
        self.api = build_opener(ProxyHandler({}))
        self.active_batch = None

    def run(self, command, *, source=None, log=None, timeout=None):
        if log is not None:
            with log.open("w", encoding="utf-8") as output:
                return subprocess.run(command, cwd=ROOT, env=self.env, input=source, text=True,
                                      stdout=output, stderr=subprocess.STDOUT, check=True, timeout=timeout)
        result = subprocess.run(command, cwd=ROOT, env=self.env, input=source, text=True, capture_output=True,
                                timeout=timeout)
        if result.returncode:
            raise RuntimeError(result.stderr.strip() or result.stdout.strip() or f"{command[0]} failed")
        return result.stdout.strip()

    def sql(self, source, *, database="settlement_benchmark", timeout=None, **variables):
        command = [
            *self.compose, "exec", "-T", "-e", "PGOPTIONS=-c pg_stat_statements.track=none",
            "settlement-db", "psql", "-XqAt", "-v", "ON_ERROR_STOP=1", "-U", "benchmark",
            "-d", database,
        ]
        for key, value in variables.items():
            command.extend(["-v", f"{key}={value}"])
        return self.run(command, source=source, timeout=timeout)

    def read_sql(self, filename, **variables):
        source = (SCRIPTS / filename).read_text(encoding="utf-8")
        return json.loads(self.sql(source, **variables))

    def stop_app(self, log):
        self.run([*self.compose, "stop", "--timeout", "20", "settlement"], log=log)
        self.require_no_db_clients()

    def require_no_db_clients(self):
        sessions = self.sql("SELECT count(*) FROM pg_stat_activity WHERE datname = current_database() "
                            "AND backend_type = 'client backend' AND pid <> pg_backend_pid();")
        if sessions != "0":
            raise ValueError(f"Expected no open benchmark DB clients, found {sessions}.")

    def remove_images(self):
        for image in self.app_images:
            if self.run(["docker", "image", "ls", "--quiet", image], timeout=30):
                self.run(["docker", "image", "rm", image], timeout=60)

    def cleanup(self, directory, *, keep_db, remove_images, extra_services=()):
        if self.active_batch:
            containers = self.run(["docker", "container", "ls", "--all", "--format", "{{.Names}}",
                                   "--filter", f"label=com.docker.compose.project={self.project}"], timeout=30)
            if self.active_batch in containers.splitlines():
                self.run(["docker", "container", "rm", "--force", "--volumes", self.active_batch],
                         log=directory / "docker-batch-rm.log", timeout=60)
            self.active_batch = None
        if keep_db:
            self.run([*self.compose, "rm", "--stop", "--force", "--volumes", "settlement", *extra_services],
                     log=directory / "docker-api-rm.log", timeout=60)
        else:
            self.run([*self.compose, "down", "--volumes", "--remove-orphans"],
                     log=directory / "docker-down.log", timeout=60)
        if remove_images:
            self.remove_images()

    def save_failure_logs(self, directory, batch_artifact="job1"):
        logs = [([*self.compose, "logs", "--no-color"], "docker-failure.log")]
        if self.active_batch:
            logs.append((["docker", "logs", self.active_batch], f"{batch_artifact}.log"))
        for command, filename in logs:
            path = directory / filename
            if path.exists():
                continue
            try:
                self.run(command, log=path, timeout=30)
            except (OSError, RuntimeError, subprocess.SubprocessError) as error:
                print(f"Could not capture {filename}: {error}", flush=True)
        try:
            containers = self.run([*self.compose, "ps", "--all", "--quiet"], timeout=30).splitlines()
            save_json(directory / "containers-after-failure.json",
                      {container: self.describe_container(container) for container in containers})
        except (OSError, ValueError, RuntimeError, subprocess.SubprocessError) as error:
            print(f"Could not capture container state: {error}", flush=True)

    def start_services(self, log):
        self.run([*self.compose, "up", "-d", "--wait", "--wait-timeout", "180", "--no-build",
                  "settlement", "settlement-db"], log=log)

    def start(self, directory):
        self.start_services(directory / "docker-up.log")
        containers = {}
        for service in ("settlement", "settlement-db"):
            container = self.run([*self.compose, "ps", "-q", service])
            containers[service] = self.describe_container(container)
        save_json(directory / "containers.json", containers)
        self.refresh_api_address()
        self.sql("CREATE EXTENSION IF NOT EXISTS pg_stat_statements;")
        self.initialize_batch_metadata()

    def initialize_batch_metadata(self):
        if self.sql("SELECT to_regclass('public.batch_job_instance') IS NOT NULL;") == "t":
            return
        batch_jar = ROOT / "service" / "settlement" / "batch" / "build" / "libs" / "settlement-batch-benchmark.jar"
        with ZipFile(batch_jar) as executable:
            batch_core = next(name for name in executable.namelist()
                              if name.startswith("BOOT-INF/lib/spring-batch-core-") and name.endswith(".jar"))
            with ZipFile(BytesIO(executable.read(batch_core))) as library:
                schema = library.read("org/springframework/batch/core/schema-postgresql.sql").decode("utf-8")
        self.sql(schema)

    def describe_container(self, container):
        details = self.run(["docker", "inspect", "--format",
                            "{{.Image}} {{.HostConfig.NanoCpus}} {{.HostConfig.Memory}} "
                            "{{.HostConfig.ShmSize}} "
                            "{{json .HostConfig.PortBindings}} {{.State.OOMKilled}} "
                            "{{.State.Status}} {{.State.ExitCode}}", container], timeout=30)
        image, nanocpus, memory, shm_size, bindings, oom_killed, status, exit_code = details.split()
        return {"image_id": image, "cpus": int(nanocpus) / 1e9, "memory_bytes": int(memory),
                "shm_bytes": int(shm_size),
                "port_bindings": json.loads(bindings), "oom_killed": oom_killed == "true",
                "status": status, "exit_code": int(exit_code)}

    def refresh_api_address(self):
        address = self.run([*self.compose, "port", "settlement", "9002"])
        if not re.fullmatch(r"127\.0\.0\.1:[1-9]\d*", address):
            raise ValueError(f"Expected a loopback benchmark API address, got {address!r}.")
        self.seed_url = f"http://{address}{SEED_API_PATH}"

    def seed(self, plan, path, *, prepare_calculations=False, timeout=None):
        url = self.seed_url + "&prepareCalculations=true" if prepare_calculations else self.seed_url
        request = Request(url, data=json.dumps(plan).encode("utf-8"), method="POST",
                          headers={"Content-Type": "application/json"})
        wait_seconds = self.timeout if timeout is None else timeout
        if wait_seconds == 0:
            wait_seconds = None
        try:
            with self.api.open(request, timeout=wait_seconds) as response:
                if response.status != 204:
                    raise ValueError(f"Unexpected seed HTTP status: {response.status}.")
        except HTTPError as error:
            path.write_bytes(error.read())
            raise
        except SocketTimeout as error:
            save_json(path, {"status": "TIMEOUT", "timeout_seconds": wait_seconds})
            if wait_seconds is None:
                raise
            raise TimeoutError(f"Waited {wait_seconds}s for the seed HTTP response.") from error
        save_json(path, {"status": 204})

    def run_job1(self, month, directory, *, mode="single", workers=2, rows_per_partition=1_000_000,
                 created_from=None, monitor=None):
        year, month_number = map(int, month.split("-"))
        business_date = f"{month}-{monthrange(year, month_number)[1]}"
        cutoff = self.job1_input_cutoff.isoformat()
        window = {
            "settlement_month": month,
            "business_date": business_date,
            "input_cutoff_at": cutoff,
        }
        job_name, profile = CALCULATION_MODES[mode]
        arguments = [f"--settlement.batch.business-date={business_date}",
                     f"--settlement.batch.input-cutoff-at={cutoff}"]
        if profile:
            arguments.append(f"--spring.profiles.active=dev,benchmark-job1,{profile}")
        if mode == "exact":
            arguments.extend((f"--settlement.batch.calculate.workers={workers}",
                              f"--settlement.batch.calculate.rows-per-partition={rows_per_partition}"))
        if mode == "time":
            window["created_from"] = created_from.isoformat()
            arguments.extend((f"--settlement.batch.calculate.job-name={job_name}",
                              f"--settlement.benchmark.job1.created-from={window['created_from']}"))
        save_json(directory / "calculation-window.json", window)
        return self.run_batch_job(month, directory, command="calculate", job_name=job_name, artifact="job1",
                                  arguments=arguments, monitor=monitor)

    def run_batch_job(self, month, directory, *, command, job_name, artifact, arguments=(), monitor=None,
                      allow_failure=False):
        run_id = str(uuid4())
        container = f"{self.project}-batch-{run_id}"
        log = directory / f"{artifact}.log"
        result_file = directory / f"{artifact}-result.json"
        started = time.monotonic()
        self.active_batch = container
        self.run([*self.compose, "run", "--detach", "--no-deps", "--name", container, "settlement-batch",
                  f"--settlement.batch.job={command}", f"--settlement.batch.month={month}",
                  f"--settlement.batch.run-id={run_id}", *arguments])
        try:
            with monitor(container) if monitor is not None else nullcontext():
                exit_code = int(self.run(["docker", "wait", container], timeout=self.timeout))
                process_ms = round((time.monotonic() - started) * 1000)
        except subprocess.TimeoutExpired:
            save_json(result_file, {"runId": run_id, "container": container, "status": "WAIT_TIMEOUT"})
            raise
        self.run(["docker", "logs", container], log=log)
        raw_result = next((line[len(BATCH_RESULT_PREFIX):] for line in log.read_text(encoding="utf-8").splitlines()
                           if line.startswith(BATCH_RESULT_PREFIX)), None)
        result = json.loads(raw_result) if raw_result else {}
        report = {"container": container, "requestedRunId": run_id, "exitCode": exit_code,
                  "processMs": process_ms, "runtime": self.describe_container(container), **result}
        save_json(result_file, report)
        self.run(["docker", "container", "rm", "--volumes", container])
        self.active_batch = None
        completed = (exit_code == 0 and result.get("status") == "COMPLETED"
                     and result.get("job") == job_name
                     and result.get("settlementMonth") == month and result.get("runId") == run_id
                     and isinstance(result.get("elapsedMs"), int))
        if not completed and not allow_failure:
            raise ValueError(f"{job_name} for {month} failed. See {result_file.name} and {log.name}.")
        if allow_failure:
            return {**report, "completed": completed}, process_ms
        return report, process_ms

    def apply_indexes(self, index_layout):
        if index_layout != "current":
            index_sql = (SCRIPTS / "settlement_benchmark_indexes.sql").read_text(encoding="utf-8")
            self.sql(index_sql, partial_target="true" if index_layout in ("target-only", "consolidated") else "false",
                     consolidated="true" if index_layout == "consolidated" else "false",
                     optimized="true" if index_layout == "optimized" else "false")

    def prepare_database(self, plan, directory, *, index_layout, target_fillfactor):
        previous_month = plan["previous_month"][:7]
        month = plan["target_month"][:7]
        self.start(directory)
        self.apply_indexes(index_layout)
        if target_fillfactor is not None:
            self.sql("ALTER TABLE public.settlement_targets SET (fillfactor = :fillfactor);",
                     fillfactor=target_fillfactor)
        print(f"  Seeding {previous_month} history and {month} targets", flush=True)
        self.seed(plan, directory / "seed-response.json")
        self.job1_input_cutoff = datetime.now(timezone.utc)
        self.stop_app(directory / "docker-stop-after-seed.log")
        self.sql("ANALYZE;")

    def prepare_comparison_database(self, plan, directory, *, target_fillfactor, index_layout="current"):
        self.prepare_database(plan, directory, index_layout=index_layout, target_fillfactor=target_fillfactor)
        self.freeze_comparison_database()

    def freeze_comparison_database(self):
        self.sql("""
            ALTER DATABASE settlement_benchmark RENAME TO settlement_benchmark_prepared;
            ALTER DATABASE settlement_benchmark_prepared ALLOW_CONNECTIONS false;
        """, database="postgres")

    def restore_comparison_database(self, directory, *, index_layout):
        started = time.monotonic()
        self.sql("""
            DROP DATABASE IF EXISTS settlement_benchmark;
            CREATE DATABASE settlement_benchmark TEMPLATE settlement_benchmark_prepared STRATEGY FILE_COPY;
        """, database="postgres")
        clone_ms = round((time.monotonic() - started) * 1000)
        started = time.monotonic()
        self.apply_indexes(index_layout)
        save_json(directory / "preparation-timing.json", {
            "db_clone_ms": clone_ms,
            "index_setup_ms": round((time.monotonic() - started) * 1000),
        })

    def collect_update_wal(self, plan, directory):
        self.sql("CREATE EXTENSION IF NOT EXISTS pg_walinspect;")
        source = (SCRIPTS / "settlement_benchmark_update_wal.sql").read_text(encoding="utf-8")
        print(f"  Inspecting WAL for {UPDATE_WAL_SAMPLE_ROWS:,} payment status updates", flush=True)
        output = self.sql(source, month=plan["target_month"][:7], sample_rows=UPDATE_WAL_SAMPLE_ROWS,
                          completed_at=f"{plan['target_month']} 00:00:00")
        (directory / "update-wal-output.txt").write_text(output + "\n", encoding="utf-8")
        explain, end = json.JSONDecoder().raw_decode(output)
        result = json.loads(output[end:])
        save_json(directory / "update-explain.json", explain)
        save_json(directory / "update-wal.json", result)
        if (result["sample_rows"] != UPDATE_WAL_SAMPLE_ROWS or result["updated_rows"] != UPDATE_WAL_SAMPLE_ROWS
                or not result["sample_id_hash"]):
            raise ValueError("Unexpected UPDATE WAL sample or update count. See update-wal.json.")
        plan_node = explain[0]["Plan"]
        records = sum(row["wal_records"] for row in result["relations"])
        if not records or records > plan_node["WAL Records"]:
            raise ValueError("Unexpected relation WAL record count. See update-wal.json and update-explain.json.")
        return result, explain[0]

    def reset_postgres_for_measurement(self, directory, *, cooldown_seconds=0):
        timing_path = directory / "preparation-timing.json"
        timing = json.loads(timing_path.read_text(encoding="utf-8")) if timing_path.exists() else {}
        started = time.monotonic()
        self.sql("CHECKPOINT;")
        timing["checkpoint_ms"] = round((time.monotonic() - started) * 1000)
        started = time.monotonic()
        self.run([*self.compose, "restart", "--timeout", "60", "settlement-db"],
                 log=directory / "docker-db-restart.log", timeout=90)
        self.run([*self.compose, "up", "-d", "--wait", "--wait-timeout", "90",
                  "--no-build", "--no-recreate", "settlement-db"],
                 log=directory / "docker-db-ready.log", timeout=110)
        timing["postgres_restart_and_ready_ms"] = round((time.monotonic() - started) * 1000)
        if cooldown_seconds:
            print(f"  Cooling down for {cooldown_seconds:,} seconds before measurement", flush=True)
            started = time.monotonic()
            time.sleep(cooldown_seconds)
            timing["cooldown_ms"] = round((time.monotonic() - started) * 1000)
        save_json(timing_path, timing)

    def capture_db_resources(self, path):
        # Raw Linux container counters cover memory pressure, CPU limits and I/O.
        # Files vary with the cgroup version and host kernel.
        self.run([*self.compose, "exec", "-T", "settlement-db", "sh", "-c", r"""
            df -k /var/lib/postgresql/data
            for file in cpu.stat cpu.pressure io.stat io.pressure memory.current memory.peak \
                memory.events memory.pressure; do
                path="/sys/fs/cgroup/$file"
                if [ -r "$path" ]; then
                    printf '\n%s\n' "$file"
                    cat "$path"
                fi
            done
        """], log=path, timeout=20)

    def wal_measurement(self, directory, db, before, after):
        log = directory / "postgres-measurement.log"
        self.run(["docker", "logs", "--since", before["captured_at"], "--until", after["captured_at"], db],
                 log=log, timeout=30)
        checkpoint_flags = re.findall(r"\bcheckpoint starting:([^\n]*)", log.read_text(encoding="utf-8"))
        return {
            "max_wal_size": before["settings"]["max_wal_size"],
            "checkpoint_timeout": before["settings"]["checkpoint_timeout"],
            "checkpoint_completion_target": before["settings"]["checkpoint_completion_target"],
            "checkpoint_log_starts": len(checkpoint_flags),
            "checkpoint_wal_starts": sum("wal" in flags.split() for flags in checkpoint_flags),
            "pg_wal_bytes_before": before["wal_directory_bytes"],
            "pg_wal_bytes_after": after["wal_directory_bytes"],
            "db_io_full_stall_ms": db_io_full_stall_ms(
                directory / "db-resources-before.txt", directory / "db-resources-after.txt"),
        }

    def read_job1_step_executions(self, run_id, directory, *, mode="single"):
        job_name, _ = CALCULATION_MODES[mode]
        executions = self.read_sql("settlement_benchmark_job1_steps.sql", run_id=run_id, job_name=job_name)
        save_json(directory / "job1-step-executions.json", executions)
        names = tuple(step["name"] for step in executions)
        if mode != "exact":
            expected = names == JOB_STEPS
        else:
            expected = all(name in names for name in (PREPARATION_STEP, LEGACY_STEP)) and all(
                manager in names and any(name.startswith(prefix) for name in names)
                for manager, prefix in PARTITION_STEPS.values())
        if not expected or any(step["status"] != "COMPLETED" for step in executions):
            raise ValueError("Expected all current Job 1 steps to complete. See job1-step-executions.json.")
        return {step["name"]: step for step in executions}

    def collect(self, plan, directory, *, verify_details, cooldown_seconds=0, mode="single",
                workers=2, rows_per_partition=1_000_000, created_from=None):
        month = plan["target_month"][:7]
        if verify_details:
            seed_profile = self.read_sql("settlement_benchmark_seed_profile.sql", month=plan["target_month"])
            save_json(directory / "seed-profile.json", seed_profile)
            check_seed_profile(seed_profile, plan)
            checks = self.read_sql("settlement_benchmark_checks.sql", month=plan["target_month"])
            save_json(directory / "checks-before.json", checks)
            check_rows(checks, plan, completed=False)
        self.reset_postgres_for_measurement(directory, cooldown_seconds=cooldown_seconds)
        self.capture_db_resources(directory / "db-resources-before.txt")
        before = self.read_sql("settlement_benchmark_snapshot.sql")
        save_json(directory / "db-before.json", before)
        if before["max_wal_size_bytes"] != self.max_wal_size_gib * 1024**3:
            raise ValueError("PostgreSQL max_wal_size differs from the requested value. See db-before.json.")

        print(f"  Measuring Job 1 for {month}", flush=True)
        resource_path = directory / "resources.json"
        db = self.run([*self.compose, "ps", "--format", "{{.Name}}", "settlement-db"])

        def monitor(container):
            return monitor_resources(self, resource_path, {"batch": container, "db": db})

        job, process_ms = self.run_job1(month, directory, mode=mode, workers=workers,
                                       rows_per_partition=rows_per_partition, created_from=created_from,
                                       monitor=monitor)
        self.require_no_db_clients()
        after = self.read_sql("settlement_benchmark_snapshot.sql")
        save_json(directory / "db-after.json", after)
        self.capture_db_resources(directory / "db-resources-after.txt")
        run_id = job["runId"]
        executions = self.read_job1_step_executions(run_id, directory, mode=mode)
        log = (directory / "job1.log").read_text(encoding="utf-8")
        lines = [line for line in log.splitlines() if f"runId={run_id} " in line]

        if verify_details:
            checks = self.read_sql("settlement_benchmark_checks.sql", month=plan["target_month"])
            save_json(directory / "checks-after.json", checks)
            check_rows(checks, plan, completed=True)
        steps = summarize_logs(lines)
        save_json(directory / "steps.json", steps)
        check_logs(steps, expected_counts(plan), plan["seller_count"], mode=mode)
        result, statements = compare_snapshots(before, after)
        result["wal_measurement"] = self.wal_measurement(directory, db, before, after)
        result["resource_metrics"] = resource_metrics(
            json.loads(resource_path.read_text(encoding="utf-8")),
            {"batch": job["runtime"], "db": self.describe_container(db)},
        )
        expected = sum(expected_counts(plan).values())
        expected_updates = 0 if mode == "time" else expected
        target_updates = result["tables"]["settlement_targets"]["n_tup_upd"]
        calculation_inserts = result["tables"]["settlement_target_calculations"]["n_tup_ins"]
        grade_inserts = result["tables"]["seller_grades"]["n_tup_ins"]
        if grade_inserts != 0:
            save_json(directory / "table-deltas.json", result["tables"])
            raise ValueError(f"Job 1 unexpectedly inserted {grade_inserts} seller grades.")
        settlement_inserts = result["tables"]["settlements"]["n_tup_ins"]
        if (target_updates != expected_updates or calculation_inserts != expected
                or settlement_inserts != plan["seller_count"]):
            save_json(directory / "table-deltas.json", result["tables"])
            raise ValueError(f"Expected {expected_updates} target updates and {expected} result inserts, found "
                             f"{target_updates} updates and {calculation_inserts} inserts. "
                             f"Expected {plan['seller_count']} monthly settlements, found {settlement_inserts}.")
        return {"run_id": run_id, "elapsed_ms": job["elapsedMs"], "process_ms": process_ms,
                "steps": steps, "step_executions": executions,
                "query_index_footprint": query_index_footprint(after), **result}, statements


def make_plans(args):
    if args.repeat < 1 or args.chunk_size < 1 or args.timeout < 1:
        raise ValueError("Repeat, chunk size, and timeout must be positive.")
    args.payments_per_month = None
    if args.sellers is None:
        args.rows_per_month = min(args.rows)
        args.sellers = build_plan(args)["seller_count"]
    plans = []
    for rows in args.rows:
        args.rows_per_month = rows
        plans.append(build_plan(args))
    return plans


def record_update_wal(directory, runs, relations, result, explain, *, rows, repetition, layout, artifact):
    metadata = {"rows_input": rows, "pair": repetition, "index_layout": layout,
                "directory": str(artifact.relative_to(directory)), "sample_id_hash": result["sample_id_hash"]}
    node = explain["Plan"]
    runs.append({
        **metadata,
        "updated_rows": result["updated_rows"],
        "update_ms": explain["Execution Time"],
        "wal_records": node["WAL Records"],
        "wal_fpi": node["WAL FPI"],
        "wal_bytes": node["WAL Bytes"],
        "shared_blocks_hit": node["Shared Hit Blocks"],
        "shared_blocks_read": node["Shared Read Blocks"],
        "shared_blocks_dirtied": node["Shared Dirtied Blocks"],
        "shared_blocks_written": node["Shared Written Blocks"],
        "block_read_ms": node.get("I/O Read Time"),
        "block_write_ms": node.get("I/O Write Time"),
    })
    relations.extend({**metadata, **row} for row in result["relations"])
    write_csv(directory / "update-wal-runs.csv", runs)
    write_csv(directory / "update-wal-relations.csv", relations)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--month", default="26-06")
    parser.add_argument("--rows", type=int, nargs="+", default=[100_000], help="Target row counts to measure.")
    parser.add_argument("--previous-rows", type=int, default=1_000_000, help="Fixed history row count.")
    parser.add_argument("--repeat", type=int, default=1)
    parser.add_argument("--chunk-size", type=int, default=1000)
    parser.add_argument("--timeout", type=int, default=7200, help="Wait timeout in seconds per job or seed request.")
    parser.add_argument("--max-wal-size-gib", type=int, default=1,
                        help="PostgreSQL max_wal_size in GiB for this benchmark (default: 1).")
    parser.add_argument("--cooldown-seconds", type=int, default=0,
                        help="Idle time after DB preparation and before each full Job 1 measurement (default: 0).")
    parser.add_argument("--output", type=Path, default=ROOT / "build" / "settlement-benchmark")
    parser.add_argument("--keep-db", action="store_true", help="Keep the last run's database, including on failure.")
    indexes = parser.add_mutually_exclusive_group()
    indexes.add_argument("--index-layout", choices=("current", "per-query", "consolidated", "optimized", "target-only"),
                         default="current",
                         help="Choose one index layout. target-only keeps the per-query calculation indexes.")
    indexes.add_argument("--compare-index-layouts", action="store_true",
                         help="Compare per-query and consolidated in alternating order. --repeat counts pairs.")
    indexes.add_argument("--compare-target-indexes", action="store_true",
                         help="Compare per-query and target-only in alternating order. --repeat counts pairs.")
    indexes.add_argument("--inspect-update-wal", action="store_true",
                         help="Compare per-query and target-only with an isolated 1,000-row UPDATE instead of Job 1.")
    parser.add_argument("--compare-partitioning", action="store_true",
                        help="Compare single-reader and exact partitioned Job 1 on the same seed and index layout.")
    parser.add_argument("--workers", type=int, default=2, help="Concurrent workers for partitioned Job 1.")
    parser.add_argument("--rows-per-partition", type=int, default=1_000_000,
                        help="Target rows per partition, calculated separately for payment and refund.")
    parser.add_argument("--target-fillfactor", type=int,
                        help="Set settlement_targets fillfactor (10 to 100) before seeding the benchmark DB.")
    parser.add_argument("--verify-details", action="store_true",
                        help="Check seed distribution, fee calculations, and refund reconciliation in detail.")
    parser.add_argument("--dry-run", action="store_true")
    add_distribution_arguments(parser)
    args = parser.parse_args()
    if args.cooldown_seconds < 0:
        parser.error("--cooldown-seconds must be non-negative.")
    if args.max_wal_size_gib < 1:
        parser.error("--max-wal-size-gib must be positive.")
    if args.workers < 1 or args.rows_per_partition < 1:
        parser.error("--workers and --rows-per-partition must be positive.")
    if args.compare_partitioning and (args.compare_index_layouts or args.compare_target_indexes or args.inspect_update_wal):
        parser.error("--compare-partitioning requires one index layout.")
    if args.target_fillfactor is not None and not 10 <= args.target_fillfactor <= 100:
        parser.error("--target-fillfactor must be between 10 and 100.")
    try:
        plans = make_plans(args)
    except (ValueError, OverflowError) as error:
        parser.error(str(error))
    if args.inspect_update_wal and args.verify_details:
        parser.error("--verify-details validates Job 1 results and cannot be used with --inspect-update-wal.")
    if args.inspect_update_wal and any(plan["payments_per_month"] < UPDATE_WAL_SAMPLE_ROWS for plan in plans):
        parser.error(f"--inspect-update-wal needs at least {UPDATE_WAL_SAMPLE_ROWS:,} payments per input size.")
    compare_job = args.compare_index_layouts or args.compare_target_indexes
    if args.compare_target_indexes or args.inspect_update_wal:
        layouts = TARGET_INDEX_COMPARISON
    elif args.compare_index_layouts:
        layouts = INDEX_COMPARISON
    else:
        layouts = (args.index_layout,)
    compare_layouts = len(layouts) > 1
    layout_order = [layouts if i % 2 == 0 else layouts[::-1] for i in range(args.repeat)]
    if args.compare_partitioning:
        modes = tuple(CALCULATION_MODES)
        order_by_repeat = [modes if i % 2 == 0 else modes[::-1] for i in range(args.repeat)]
        variants = {mode: (args.index_layout, mode) for mode in modes}
    else:
        order_by_repeat = layout_order
        variants = {layout: (layout, "single") for layout in layouts}
    shared_template = compare_layouts or args.compare_partitioning
    if args.dry_run:
        dry_run = ({
            "plans": plans,
            "index_layout_order": layout_order,
            "database_preparation": "one_template_per_input_size",
        } if compare_layouts else plans)
        if args.inspect_update_wal:
            dry_run["update_wal_sample_rows"] = UPDATE_WAL_SAMPLE_ROWS
        if args.compare_partitioning:
            dry_run = {"plans": plans, "index_layout": args.index_layout, "calculation_order": order_by_repeat,
                       "workers": args.workers, "rows_per_partition": args.rows_per_partition,
                       "max_wal_size_gib": args.max_wal_size_gib,
                       "database_preparation": "one_template_per_input_size"}
        print(json.dumps(dry_run, indent=2))
        return 0

    suite_id = uuid4().hex[:12]
    project = f"jabaclass-benchmark-job1-{suite_id}"
    directory = args.output.resolve() / f"{datetime.now(timezone.utc):%Y%m%dT%H%M%SZ}-{suite_id}"
    directory.mkdir(parents=True)
    benchmark = Benchmark(project, args.chunk_size, args.timeout, max_wal_size_gib=args.max_wal_size_gib)
    print(f"Results: {directory}\nDocker project: {project}", flush=True)
    manifest = {"project": project, "chunk_size": args.chunk_size, "plans": plans,
                "repeat": args.repeat, "keep_db": args.keep_db, "history_source": "seed-sql", "seed_version": 3,
                "index_layout": args.index_layout, "target_fillfactor": args.target_fillfactor,
                "verify_details": args.verify_details, "timeout_seconds": args.timeout,
                "max_wal_size_gib": args.max_wal_size_gib}
    if compare_layouts:
        manifest.pop("index_layout")
        manifest["index_layout_order"] = layout_order
        manifest["database_preparation"] = "one_template_per_input_size"
    if args.compare_partitioning:
        manifest.update(calculation_order=order_by_repeat, workers=args.workers,
                        rows_per_partition=args.rows_per_partition,
                        database_preparation="one_template_per_input_size")
    if args.inspect_update_wal:
        manifest["update_wal_sample_rows"] = UPDATE_WAL_SAMPLE_ROWS
    else:
        manifest.update(
            benchmark_protocol_version=1,
            cooldown_seconds=args.cooldown_seconds,
            job=JOB_NAME,
            steps=JOB_STEPS,
            input_state="unprocessed_targets_with_closed_previous_month",
            database_start_state="checkpoint_and_postgres_restart_per_run",
            resource_sampling="docker_stats_for_batch_and_postgres_during_batch_process",
        )
    save_json(directory / "manifest.json", manifest)
    reports = {}
    for variant in variants:
        report_dir = directory / variant if shared_template else directory
        report_dir.mkdir(exist_ok=True)
        reports[variant] = (report_dir, [], [])
    comparison = []
    partition_runs = []
    update_wal_runs = []
    update_wal_relations = []
    trial = 0
    total_trials = len(plans) * args.repeat * len(variants)
    current = directory
    try:
        host = benchmark.run(["docker", "info", "--format", "{{.Architecture}} {{.NCPU}} {{.MemTotal}}"])
        manifest["docker_vm_arch_cpus_mem_bytes"] = host
        save_json(directory / "manifest.json", manifest)
        benchmark.run(["./gradlew", ":service:settlement:benchmarkBootJar"], log=directory / "gradle-build.log")
        manifest["jar_sha256"] = {
            module: file_sha256(ROOT / f"service/settlement/{module}/build/libs/settlement-{module}-benchmark.jar")
            for module in ("api", "batch")
        }
        save_json(directory / "manifest.json", manifest)
        services = ["settlement"] if args.inspect_update_wal else ["settlement", "settlement-batch"]
        benchmark.run([*benchmark.compose, "--profile", "batch", "build", *services], log=directory / "docker-build.log")
        for plan_number, plan in enumerate(plans, start=1):
            rows = sum(expected_counts(plan).values())
            if shared_template:
                current = directory / f"prepare-{plan_number:03d}-{rows}"
                current.mkdir()
                benchmark.prepare_comparison_database(plan, current, target_fillfactor=args.target_fillfactor,
                    index_layout=args.index_layout if args.compare_partitioning else "current")
            for repetition, order in enumerate(order_by_repeat, start=1):
                pair = {}
                for variant in order:
                    layout, mode = variants[variant]
                    trial += 1
                    report_dir, runs, statements = reports[variant]
                    layout_run = trial if args.inspect_update_wal else len(runs) + 1
                    current = report_dir / f"{layout_run:03d}-{rows}-r{repetition}"
                    current.mkdir()
                    print(f"{rows:,} rows, {variant}, repetition {repetition}/{args.repeat} "
                          f"(run {trial}/{total_trials})", flush=True)
                    if shared_template:
                        benchmark.restore_comparison_database(current,
                            index_layout="current" if args.compare_partitioning else layout)
                    else:
                        benchmark.prepare_database(plan, current, index_layout=layout,
                                                   target_fillfactor=args.target_fillfactor)
                    if args.inspect_update_wal:
                        result, explain = benchmark.collect_update_wal(plan, current)
                        if pair and result["sample_id_hash"] != next(iter(pair.values())):
                            raise ValueError("UPDATE WAL layouts selected different payment targets.")
                        pair[layout] = result["sample_id_hash"]
                        record_update_wal(directory, update_wal_runs, update_wal_relations, result, explain,
                                          rows=rows, repetition=repetition, layout=layout, artifact=current)
                    else:
                        result, sql = benchmark.collect(plan, current, verify_details=args.verify_details,
                            cooldown_seconds=args.cooldown_seconds, mode=mode, workers=args.workers,
                            rows_per_partition=args.rows_per_partition)
                        save_json(current / "metrics.json", result)
                        runs.append({"directory": current.name, "rows": rows, "repetition": repetition, **result})
                        statements.extend({"run_id": result["run_id"], "rows_input": rows, **row} for row in sql)
                        if args.compare_partitioning:
                            partition_runs.append({"rows": rows, "round": repetition, "run_order": trial,
                                "mode": mode, "configured_workers": 1 if mode == "single" else args.workers,
                                "index_layout": layout, "directory": str(current.relative_to(directory)),
                                **partition_comparison_metrics(result, mode, rows)})
                            write_csv(directory / "partition-comparison.csv", partition_runs)
                            write_csv(report_dir / "statement_deltas.csv", statements)
                        else:
                            write_report(report_dir, runs, statements)
                        if compare_job:
                            pair[layout] = index_comparison_metrics(result, sql)
                    if not shared_template:
                        final_run = trial == total_trials
                        benchmark.cleanup(current, keep_db=final_run and args.keep_db, remove_images=final_run)
                if compare_job:
                    before, after = (pair[layout] for layout in layouts)
                    row = {"rows": rows, "pair": repetition, "first_layout": order[0]}
                    row.update(before_layout=layouts[0], after_layout=layouts[1])
                    for key in before:
                        row[f"before_{key}"] = before[key]
                        row[f"after_{key}"] = after[key]
                        row[f"{key}_reduction_pct"] = (
                            round(100 * (before[key] - after[key]) / before[key], 3) if before[key] else None
                        )
                    comparison.append(row)
                    write_index_comparison(directory, comparison, before)
            if shared_template:
                final_run = trial == total_trials
                keep_db = final_run and args.keep_db
                if keep_db:
                    benchmark.sql("DROP DATABASE settlement_benchmark_prepared;", database="postgres")
                benchmark.cleanup(current, keep_db=keep_db, remove_images=final_run)
    except (OSError, KeyError, ValueError, RuntimeError, subprocess.SubprocessError, KeyboardInterrupt) as error:
        try:
            (current / "error.txt").write_text(f"{type(error).__name__}: {error}\n", encoding="utf-8")
        except OSError as log_error:
            print(f"Could not save error.txt: {log_error}", flush=True)
        benchmark.save_failure_logs(current)
        try:
            benchmark.cleanup(current, keep_db=args.keep_db, remove_images=True)
        except (OSError, RuntimeError, subprocess.SubprocessError) as cleanup_error:
            print(f"Could not finish Docker cleanup for {project}: {cleanup_error}", flush=True)
        else:
            if args.keep_db:
                print(f"Database cleanup skipped (--keep-db): {project}", flush=True)
            else:
                print(f"Docker resources removed: {project}", flush=True)
        print(f"Stopped. {type(error).__name__}: {error}. See {current / 'error.txt'}.", flush=True)
        return 1
    if args.compare_partitioning:
        report = "partition-comparison.csv"
    else:
        report = "update-wal-relations.csv" if args.inspect_update_wal else "comparison.csv" if compare_job else "summary.md"
    if args.keep_db:
        print(f"PostgreSQL retained: {project}", flush=True)
    print(f"Report: {directory / report}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())

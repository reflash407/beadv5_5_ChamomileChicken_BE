"""Summarize settlement Job 1 logs and PostgreSQL counter deltas."""

import csv
import math
import re
from statistics import median


STATEMENT_FIELDS = (
    "calls", "rows", "total_exec_time", "shared_blks_hit", "shared_blks_read", "shared_blks_dirtied",
    "shared_blks_written", "temp_blks_read", "temp_blks_written", "blk_read_time", "blk_write_time",
    "wal_records", "wal_fpi", "wal_bytes",
)
JIT_FIELDS = (
    "jit_functions", "jit_generation_time", "jit_inlining_time", "jit_optimization_time", "jit_emission_time",
)
SQL_CATEGORIES = {
    "cursor_read": (r"\bselect t\.\* from (?:settlement_targets|time_window_targets) t "
                    r"join settlements s on .*t\.target_type"),
    "partition_count": r"^select count\(\*\) from settlement_targets t join settlements s on .*t\.target_type",
    "partition_hourly_count": r"^select date_trunc\(.+?t\.occurred_at\) as hour_start, count\(\*\) as candidate_count",
    "partition_boundary": r"^select occurred_at, id from \( select t\.occurred_at, t\.id, row_number\(\) over",
    "settlement_preparation_read": r"\bselect eligible\.seller_id from",
    "settlement_insert": r"^insert into settlements\s*\(",
    "prepared_settlement_lookup": r"^select seller_id, id from settlements where",
    "legacy_calculation_read": r"^select c\.id, s\.id as settlement_id,",
    "legacy_calculation_link": r"^update settlement_target_calculations set settlement_id",
    "target_update": r"^update settlement_targets(?: as target)? set calculation_status",
    "calculation_insert": r"^insert into settlement_target_calculations",
    "grade_insert": r"^insert into seller_grades",
    "refund_original": (r"^select c\.\*, t\.order_id as original_order|"
                        r"^select .+ from settlement_targets \w+ join settlement_target_calculations \w+"),
    "existing_calculation": (r"^select .+ from settlement_target_calculations(?: \w+)? "
                             r"where (?:\w+\.)?settlement_target_id\s+in\b"),
    "row_lock": r"\bfor (?:no key )?update\b",
}
MAX_QUERY_PREVIEW = 8192
JOB1_INDEX_TABLES = ("settlement_targets", "settlement_target_calculations")


def summarize_logs(lines):
    steps, chunks = {}, {}
    for line in lines:
        match = re.search(r"\[SETTLEMENT_(READER_START|STEP|CHUNK)\] (.*)", line)
        if match is None:
            continue
        event, body = match.groups()
        values = dict(re.findall(r"(\w+)=([^\s]+)", body))
        step_name = values["step"]
        step = steps.setdefault(step_name, {})
        if event == "STEP":
            step["status"] = values["status"]
            for key in ("elapsedMs", "readCount", "writeCount", "filterCount", "commits", "rollbacks"):
                step[key] = int(values[key])
        elif event == "READER_START":
            step["beforeFirstReadMs"] = int(values["beforeFirstReadMs"])
        else:
            chunks.setdefault(step_name, []).append(values)
    for name, step in steps.items():
        step_chunks = chunks.get(name, [])
        committed = [chunk for chunk in step_chunks if chunk["outcome"] == "COMMITTED"]
        step["committedChunks"] = len(committed)
        step["uncommittedChunks"] = len(step_chunks) - len(committed)
        step["chunkReadCount"] = sum(int(chunk["readCount"]) for chunk in committed)
        step["chunkWriteCount"] = sum(int(chunk["writeCount"]) for chunk in committed)
        for key in ("readMs", "writeMs", "processWorkMs", "processWallMs", "chunkMs"):
            timings = sorted(float(chunk[key]) for chunk in committed)
            step[key] = {
                "total": round(sum(timings), 3), "max": timings[-1] if timings else None,
                "p95": timings[math.ceil(len(timings) * 0.95) - 1] if timings else None,
            }
    return steps


def statement_category(query):
    query = " ".join(query.lower().split())
    for category, pattern in SQL_CATEGORIES.items():
        if re.search(pattern, query):
            return category
    if re.search(r"\b(seller_grades|seller_grade_policies|seller_promotions|settlement_promotions|settlement_seller_profiles)\b",
                 query):
        return "seller_policy"
    return "other"


def counters(after, before, keys):
    return {key: after[key] - before.get(key, 0) for key in keys if after[key] is not None}


def compare_snapshots(before, after, *, classify=statement_category):
    if before["server_started_at"] != after["server_started_at"]:
        raise ValueError("PostgreSQL restarted during the run.")
    for group in ("wal", "bgwriter", "statements_info"):
        if before[group]["stats_reset"] != after[group]["stats_reset"]:
            raise ValueError(f"PostgreSQL reset {group} counters during the run.")
    if before["statements_info"]["dealloc"] != after["statements_info"]["dealloc"]:
        raise ValueError("pg_stat_statements evicted entries during the run. Increase pg_stat_statements.max.")
    previous = {(row["queryid"], row["toplevel"]): row for row in before["statements"]}
    statements = []
    for row in after["statements"]:
        fields = (*STATEMENT_FIELDS, *(field for field in JIT_FIELDS if field in row))
        values = counters(row, previous.get((row["queryid"], row["toplevel"]), {}), fields)
        if values["calls"] > 0:
            query = row["query"]
            statements.append({"category": classify(query), "queryid": row["queryid"],
                               "toplevel": row["toplevel"], "query": query[:MAX_QUERY_PREVIEW],
                               "query_truncated": len(query) > MAX_QUERY_PREVIEW, **values})
    statements.sort(key=lambda row: row["total_exec_time"], reverse=True)
    sql_by_category = {}
    category_fields = (("exec_ms", "total_exec_time"), ("calls", "calls"), ("wal_bytes", "wal_bytes"),
                       ("wal_fpi", "wal_fpi"), ("blk_read_ms", "blk_read_time"), ("blk_write_ms", "blk_write_time"))
    for row in statements:
        category = sql_by_category.setdefault(row["category"], dict.fromkeys((key for key, _ in category_fields), 0))
        for key, source in category_fields:
            category[key] += row[source]

    tables_before = {row["relname"]: row for row in before["tables"]}
    tables = {row["relname"]: counters(row, tables_before[row["relname"]], (
        "n_tup_ins", "n_tup_upd", "n_tup_hot_upd", "n_tup_newpage_upd", "seq_scan", "idx_scan",
        "seq_tup_read", "idx_tup_fetch", "autovacuum_count", "autoanalyze_count",
    )) for row in after["tables"]}
    wal = counters(after["wal"], before["wal"], (
        "wal_bytes", "wal_records", "wal_fpi", "wal_buffers_full", "wal_write", "wal_sync",
        "wal_write_time", "wal_sync_time",
    ))
    bgwriter = counters(after["bgwriter"], before["bgwriter"], (
        "checkpoints_timed", "checkpoints_req", "checkpoint_write_time", "checkpoint_sync_time",
        "buffers_checkpoint", "buffers_clean", "buffers_backend", "buffers_backend_fsync",
    ))
    io_keys = ("backend_type", "object", "context")
    io_before = {tuple(row[key] for key in io_keys): row for row in before["io"]}
    io = []
    for row in after["io"]:
        key = tuple(row[field] for field in io_keys)
        previous_io = io_before[key]
        if previous_io["stats_reset"] != row["stats_reset"]:
            raise ValueError("PostgreSQL reset I/O counters during the run.")
        values = counters(row, previous_io, (
            "reads", "read_time", "writes", "write_time", "writebacks", "writeback_time",
            "extends", "extend_time", "hits", "evictions", "fsyncs", "fsync_time",
        ))
        if any(values.values()):
            io.append({**dict(zip(io_keys, key)), **values})
    return {
        "wal": wal, "bgwriter": bgwriter, "io": io, "tables": tables, "sql_by_category": sql_by_category,
        "wal_position_bytes": after["wal_position_bytes"] - before["wal_position_bytes"],
    }, statements


def write_csv(path, rows):
    with path.open("w", newline="", encoding="utf-8") as output:
        if rows:
            writer = csv.DictWriter(output, fieldnames=rows[0].keys())
            writer.writeheader()
            writer.writerows(rows)


def run_metrics(run):
    row = {key: run[key] for key in ("run_id", "rows", "repetition", "directory", "elapsed_ms", "process_ms")}
    for kind, step_name in (("preparation", "settlementMonthlyPreparationStep"),
                            ("payment", "settlementPaymentTargetCalculationStep"),
                            ("refund", "settlementRefundTargetCalculationStep")):
        step = run["steps"][step_name]
        for key in ("elapsedMs", "beforeFirstReadMs", "committedChunks", "readCount", "writeCount"):
            row[f"{kind}_{key}"] = step.get(key)
        for key in ("readMs", "writeMs", "chunkMs"):
            row[f"{kind}_{key}_total"] = step[key]["total"]
            row[f"{kind}_{key}_p95"] = step[key]["p95"]
    target = run["tables"]["settlement_targets"]
    legacy = run["step_executions"]["legacySettlementCalculationStep"]
    row.update({
        "rows_per_second": round(1000 * run["rows"] / run["elapsed_ms"], 2) if run["elapsed_ms"] else None,
        "target_updates": target["n_tup_upd"], "target_hot_updates": target["n_tup_hot_upd"],
        "calculation_inserts": run["tables"]["settlement_target_calculations"]["n_tup_ins"],
        "settlement_inserts": run["tables"]["settlements"]["n_tup_ins"],
        "legacy_step_ms": legacy["elapsed_ms"], "legacy_linked_rows": legacy["write_count"],
        "wal_bytes_per_row": round(run["wal"]["wal_bytes"] / run["rows"], 2),
        "wal_lsn_bytes": run["wal_position_bytes"],
        **run["wal"],
        **run["bgwriter"],
        **run.get("wal_measurement", {}),
        **run.get("resource_metrics", {}),
    })
    return row


def index_comparison_metrics(result, statements):
    def statement_totals(category, fields):
        rows = [row for row in statements if row["category"] == category]
        if not rows:
            raise ValueError(f"Missing {category} statistics. See statement_deltas.csv.")
        return {field: sum(row[field] for row in rows) for field in fields}

    updates = statement_totals("target_update", (
        "calls", "rows", "total_exec_time", "wal_records", "wal_bytes", "wal_fpi",
        "shared_blks_hit", "shared_blks_read", "shared_blks_dirtied", "shared_blks_written",
        "blk_read_time", "blk_write_time",
    ))
    inserts = statement_totals("calculation_insert", (
        "rows", "total_exec_time", "wal_records", "wal_bytes", "shared_blks_dirtied", "shared_blks_written",
    ))
    readers = statement_totals("cursor_read", ("total_exec_time", "shared_blks_read", "temp_blks_written"))
    preparation_reader = statement_totals("settlement_preparation_read", (
        "total_exec_time", "shared_blks_read", "temp_blks_written",
    ))
    preparation_insert = statement_totals("settlement_insert", ("total_exec_time", "wal_bytes"))
    settlement_lookup = statement_totals("prepared_settlement_lookup", (
        "calls", "rows", "total_exec_time", "shared_blks_hit", "shared_blks_read", "blk_read_time", *JIT_FIELDS,
    ))
    preparation_step = result["steps"]["settlementMonthlyPreparationStep"]
    legacy_step = result["step_executions"]["legacySettlementCalculationStep"]
    expected_updates = result["tables"]["settlement_targets"]["n_tup_upd"]
    expected_inserts = result["tables"]["settlement_target_calculations"]["n_tup_ins"]
    if updates["rows"] != expected_updates or inserts["rows"] != expected_inserts:
        raise ValueError("UPDATE or INSERT SQL row count differs from table statistics. See statement_deltas.csv.")
    checkpoint = result["bgwriter"]
    client_io = [row for row in result["io"] if row["backend_type"] == "client backend"]
    return {
        "job_ms": result["elapsed_ms"],
        "writer_ms": sum(step["writeMs"]["total"] for step in result["steps"].values()),
        "calculation_writer_ms": sum(result["steps"][name]["writeMs"]["total"] for name in (
            "settlementPaymentTargetCalculationStep", "settlementRefundTargetCalculationStep")),
        "preparation_step_ms": preparation_step["elapsedMs"],
        "preparation_reader_sql_ms": preparation_reader["total_exec_time"],
        "preparation_reader_shared_blocks_read": preparation_reader["shared_blks_read"],
        "preparation_reader_temp_blocks_written": preparation_reader["temp_blks_written"],
        "preparation_insert_sql_ms": preparation_insert["total_exec_time"],
        "preparation_insert_wal_bytes": preparation_insert["wal_bytes"],
        "prepared_settlement_lookup_calls": settlement_lookup["calls"],
        "prepared_settlement_lookup_rows": settlement_lookup["rows"],
        "prepared_settlement_lookup_sql_ms": settlement_lookup["total_exec_time"],
        "prepared_settlement_lookup_shared_blocks_hit": settlement_lookup["shared_blks_hit"],
        "prepared_settlement_lookup_shared_blocks_read": settlement_lookup["shared_blks_read"],
        "prepared_settlement_lookup_block_read_ms": settlement_lookup["blk_read_time"],
        "prepared_settlement_lookup_jit_functions": settlement_lookup["jit_functions"],
        "prepared_settlement_lookup_jit_ms": sum(settlement_lookup[field] for field in JIT_FIELDS[1:]),
        "legacy_step_ms": legacy_step["elapsed_ms"],
        "legacy_linked_rows": legacy_step["write_count"],
        "legacy_link_sql_ms": sum(row["total_exec_time"] for row in statements
                                  if row["category"] in ("legacy_calculation_read", "legacy_calculation_link")),
        "settlement_inserts": result["tables"]["settlements"]["n_tup_ins"],
        "target_update_ms": updates["total_exec_time"],
        "target_update_calls": updates["calls"],
        "target_update_rows": updates["rows"],
        "target_hot_update_rows": result["tables"]["settlement_targets"]["n_tup_hot_upd"],
        "target_update_ms_per_call": round(updates["total_exec_time"] / updates["calls"], 6),
        "target_update_wal_records": updates["wal_records"],
        "target_update_wal_records_per_1000_rows": round(updates["wal_records"] * 1000 / updates["rows"], 6),
        "target_update_wal_bytes": updates["wal_bytes"],
        "target_update_wal_fpi": updates["wal_fpi"],
        "target_update_shared_blocks_hit": updates["shared_blks_hit"],
        "target_update_shared_blocks_read": updates["shared_blks_read"],
        "target_update_shared_blocks_dirtied": updates["shared_blks_dirtied"],
        "target_update_shared_blocks_written": updates["shared_blks_written"],
        "target_update_block_read_ms": updates["blk_read_time"],
        "target_update_block_write_ms": updates["blk_write_time"],
        "calculation_insert_ms": inserts["total_exec_time"],
        "calculation_insert_rows": inserts["rows"],
        "calculation_insert_wal_records": inserts["wal_records"],
        "calculation_insert_wal_bytes": inserts["wal_bytes"],
        "calculation_insert_shared_blocks_dirtied": inserts["shared_blks_dirtied"],
        "calculation_insert_shared_blocks_written": inserts["shared_blks_written"],
        "reader_sql_ms": readers["total_exec_time"],
        "reader_shared_blocks_read": readers["shared_blks_read"],
        "reader_temp_blocks_written": readers["temp_blks_written"],
        "cluster_wal_bytes": result["wal"]["wal_bytes"],
        "cluster_wal_write_ms": result["wal"]["wal_write_time"],
        "cluster_wal_sync_ms": result["wal"]["wal_sync_time"],
        "client_block_read_ms": sum(row.get("read_time", 0) for row in client_io),
        "client_block_write_ms": sum(row.get("write_time", 0) for row in client_io),
        "checkpoints_timed": checkpoint["checkpoints_timed"],
        "checkpoints_requested": checkpoint["checkpoints_req"],
        "checkpoint_write_ms": checkpoint["checkpoint_write_time"],
        "checkpoint_sync_ms": checkpoint["checkpoint_sync_time"],
        **result["query_index_footprint"],
    }


def query_index_footprint(snapshot):
    footprint = {}
    for table in JOB1_INDEX_TABLES:
        indexes = [row for row in snapshot["indexes"] if row["tablename"] == table and not row["backs_constraint"]]
        footprint[f"{table}_query_index_count"] = len(indexes)
        footprint[f"{table}_query_index_bytes"] = sum(row["bytes"] for row in indexes)
    footprint["total_query_index_count"] = sum(footprint[f"{table}_query_index_count"] for table in JOB1_INDEX_TABLES)
    footprint["total_query_index_bytes"] = sum(footprint[f"{table}_query_index_bytes"] for table in JOB1_INDEX_TABLES)
    return footprint


def write_index_comparison(directory, pairs, metrics):
    write_csv(directory / "comparison.csv", pairs)
    summary = []
    for size in sorted({row["rows"] for row in pairs}):
        group = [row for row in pairs if row["rows"] == size]
        for metric in metrics:
            row = {"rows": size, "pairs": len(group), "metric": metric,
                   "before_layout": group[0]["before_layout"], "after_layout": group[0]["after_layout"]}
            for side in ("before", "after"):
                values = [pair[f"{side}_{metric}"] for pair in group]
                row.update({f"{side}_median": median(values), f"{side}_min": min(values), f"{side}_max": max(values)})
            reductions = [pair[f"{metric}_reduction_pct"] for pair in group
                          if pair[f"{metric}_reduction_pct"] is not None]
            row["paired_reduction_pct_median"] = median(reductions) if reductions else None
            summary.append(row)
    write_csv(directory / "comparison-summary.csv", summary)


def write_report(directory, runs, statements):
    metrics = [run_metrics(run) for run in runs]
    write_csv(directory / "runs.csv", metrics)
    write_csv(directory / "statement_deltas.csv", statements)
    lines = [
        "# Settlement Job 1 benchmark", "",
        "Only runs with matching Job, Step, chunk and database results are included.",
        "Job time measures Spring Batch execution. process_ms also includes container startup and shutdown.",
        "The Job includes monthly preparation, legacy linking, and payment/refund calculation.",
        "The Reader and Writer columns below describe payment/refund chunks. Monthly preparation is recorded separately in runs.csv.",
        "Writer time includes policy reads, locking, calculation and JDBC writes.",
        "PostgreSQL WAL and checkpoint counters cover the cluster. SQL execution times do not include client time.", "",
        "| Targets | Runs | Job median ms | Job range ms | Rows/s median | Extra ms per +100k | "
        "Reader ms | Writer ms | WAL B/target | HOT % |",
        "|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|",
    ]
    prior = None
    elapsed_by_size = {}
    for size in sorted({run["rows"] for run in metrics}):
        group = [run for run in metrics if run["rows"] == size]
        durations = [run["elapsed_ms"] for run in group]
        elapsed = median(durations)
        elapsed_by_size[size] = elapsed
        throughput = [run["rows_per_second"] for run in group if run["rows_per_second"] is not None]
        rate = f"{median(throughput):,.1f}" if throughput else "–"
        slope = f"{(elapsed - prior[1]) * 100_000 / (size - prior[0]):,.1f}" if prior else "–"
        read = median(run["payment_readMs_total"] + run["refund_readMs_total"] for run in group)
        write = median(run["payment_writeMs_total"] + run["refund_writeMs_total"] for run in group)
        wal = median(run["wal_bytes_per_row"] for run in group)
        hot = median(100 * run["target_hot_updates"] / max(1, run["target_updates"]) for run in group)
        lines.append(f"| {size:,} | {len(group)} | {elapsed:,.1f} | {min(durations):,}–{max(durations):,} | "
                     f"{rate} | {slope} | {read:,.1f} | {write:,.1f} | {wal:,.1f} | {hot:.2f} |")
        prior = size, elapsed

    if any("batch_resource_samples" in run for run in metrics):
        lines.extend(["", "## Batch and PostgreSQL resources", "",
                      "Docker samples cover the batch process lifetime. CPU 100% equals one core.",
                      "Average CPU is the median of run averages. Peaks are the highest samples across runs.", "",
                      "| Targets | Batch avg CPU % | Batch peak CPU % | Batch peak MiB | "
                      "PostgreSQL avg CPU % | PostgreSQL peak CPU % | PostgreSQL peak MiB |",
                      "|---:|---:|---:|---:|---:|---:|---:|"])
        for size in sorted(elapsed_by_size):
            group = [run for run in metrics if run["rows"] == size]
            cells = []
            for role in ("batch", "db"):
                for metric, summarize in (("avg_cpu_pct_one_core", median), ("max_cpu_pct_one_core", max),
                                          ("max_sampled_memory_mib", max)):
                    key = f"{role}_{metric}"
                    values = [run[key] for run in group if run.get(key) is not None]
                    cells.append(f"{summarize(values):,.2f}" if values else "–")
            lines.append(f"| {size:,} | " + " | ".join(cells) + " |")

    baseline = [(size, elapsed) for size, elapsed in elapsed_by_size.items() if size <= 1_000_000]
    above_baseline = [(size, elapsed) for size, elapsed in elapsed_by_size.items() if size > 1_000_000]
    if len(baseline) >= 3 and above_baseline:
        mean_size = sum(size for size, _ in baseline) / len(baseline)
        mean_time = sum(elapsed for _, elapsed in baseline) / len(baseline)
        slope = (sum((size - mean_size) * (elapsed - mean_time) for size, elapsed in baseline)
                 / sum((size - mean_size) ** 2 for size, _ in baseline))
        lines.extend(["", "## Comparison with the trend through 1M", "",
                      "The reference is a linear fit of measured medians up to 1M rows.", "",
                      "| Targets | Observed ms | Reference ms | Observed minus reference ms |",
                      "|---:|---:|---:|---:|"])
        for size, elapsed in above_baseline:
            reference = mean_time + slope * (size - mean_size)
            lines.append(f"| {size:,} | {elapsed:,.1f} | {reference:,.1f} | {elapsed - reference:+,.1f} |")

    lines.extend(["", "## SQL by input size", "",
                  "Compare SQL execution time and WAL per input target to see which work grows with load.", "",
                  "| Targets | SQL group | Median SQL ms/1k targets | Median WAL B/target |",
                  "|---:|---|---:|---:|"])
    for size in sorted({run["rows"] for run in runs}):
        group = [run["sql_by_category"] for run in runs if run["rows"] == size]
        categories = {category for run in group for category in run}
        ordered = sorted(categories, key=lambda category: median(
            run.get(category, {}).get("exec_ms", 0) for run in group), reverse=True)
        for category in ordered:
            execution = median(run.get(category, {}).get("exec_ms", 0) for run in group) * 1000 / size
            wal = median(run.get(category, {}).get("wal_bytes", 0) for run in group) / size
            lines.append(f"| {size:,} | {category} | {execution:,.2f} | {wal:,.2f} |")
    (directory / "summary.md").write_text("\n".join(lines) + "\n", encoding="utf-8")

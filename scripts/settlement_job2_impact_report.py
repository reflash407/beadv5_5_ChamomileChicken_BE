"""Read observations over aligned intervals from one isolated Job 2 comparison."""
import csv
from datetime import datetime
import gzip
import json
from math import ceil
from pathlib import Path
import re


ACQUIRE_BUCKET_MS = (10, 25, 50, 100, 250, 500, 1000, 2000, 5000)


def parse_timestamp(timestamp):
    # k6 can emit nanoseconds, while Python 3.9 parses microseconds.
    timestamp = re.sub(r"\.(\d+)", lambda part: "." + part[1].ljust(6, "0")[:6], timestamp)
    return datetime.fromisoformat(timestamp.replace("Z", "+00:00"))


def nearest_rank(sorted_samples, fraction):
    return round(sorted_samples[ceil(len(sorted_samples) * fraction) - 1], 2) if sorted_samples else None


def read_sample_window(case, seconds, name):
    start = case["window_start"]
    end = start + seconds
    with (Path(case["directory"]) / f"{name}-samples.csv").open(encoding="utf-8") as source:
        samples = [{key: float(value) for key, value in row.items()} for row in csv.DictReader(source)]
    in_window = [sample for sample in samples if start < sample["time"] <= end]
    before = next((sample for sample in reversed(samples) if sample["time"] <= start), None)
    # Use the same convention at both boundaries so adjacent windows share one counter snapshot.
    after = in_window[-1] if in_window else None
    return samples, in_window, before, after


def summarize_pool(case, seconds):
    samples, in_window, before, after = read_sample_window(case, seconds, "hikari")
    covered = before is not None and after is not None
    acquires = int(after["acquire_count"] - before["acquire_count"]) if covered else None
    acquire_ms = (after["acquire_seconds"] - before["acquire_seconds"]) * 1000 / acquires if acquires else None
    histogram = {
        ms: int(after[f"acquire_le_{ms}ms"] - before[f"acquire_le_{ms}ms"]) for ms in ACQUIRE_BUCKET_MS
    } if covered else {}
    p95_upper_ms = next((ms for ms, count in histogram.items() if count >= ceil(0.95 * acquires)), None) \
        if acquires else None
    uses = after["usage_count"] - before["usage_count"] if covered else 0
    return {
        "mean_usage_ms": round(1000 * (after["usage_seconds"] - before["usage_seconds"]) / uses, 3) if uses else None,
        "mode": case["mode"], "stats_rps": case["stats_rps"],
        "api_window_seconds": round(seconds, 3), "api_pool_max": int(samples[0]["max"]),
        "samples_in_window": len(in_window),
        "peak_active_sampled": int(max(sample["active"] for sample in in_window)) if in_window else None,
        "peak_pending_sampled": int(max(sample["pending"] for sample in in_window)) if in_window else None,
        "pending_sample_pct": round(100 * sum(sample["pending"] > 0 for sample in in_window)
                                    / len(in_window), 2) if in_window else None,
        "counter_window_seconds": round(after["time"] - before["time"], 3) if covered else None,
        "timeouts": int(after["timeouts"] - before["timeouts"]) if covered else None,
        "acquires": acquires, "mean_acquire_ms": round(acquire_ms, 3) if acquire_ms is not None else None,
        "acquire_p95_bucket_upper_ms": p95_upper_ms,
        "acquire_over_100ms": acquires - histogram[100] if covered else None,
        "acquire_over_500ms": acquires - histogram[500] if covered else None,
    }


def summarize_database(case, seconds):
    _, in_window, before, after = read_sample_window(case, seconds, "pg-database")
    cpu = [100 * (b["cpu_usec"] - a["cpu_usec"]) / (1e6 * (b["time"] - a["time"]))
           for a, b in zip(in_window, in_window[1:]) if "cpu_usec" in a and "cpu_usec" in b
           and b["time"] > a["time"]]
    elapsed = after["time"] - before["time"] if before is not None and after is not None else None
    report_calls = after["report_calls"] - before["report_calls"] if elapsed else 0
    rates = {
        metric: round((after[metric] - before[metric]) / elapsed, 2) if elapsed else None
        for metric in (
            "xact_commit", "xact_rollback", "blocks_read", "blocks_hit", "block_read_ms",
            "sum_calls", "sum_blocks_read", "sum_block_read_ms",
        )
    }
    vacuum_samples = [sample for sample in in_window if "template_vacuum_workers" in sample]
    return {
        "mode": case["mode"], "stats_rps": case["stats_rps"],
        "api_window_seconds": round(seconds, 3),
        "counter_window_seconds": round(elapsed, 3) if elapsed else None,
        "samples_in_window": len(in_window),
        "report_sql_mean_ms": round((after["report_exec_ms"] - before["report_exec_ms"]) / report_calls, 2)
        if report_calls else None,
        "db_peak_cpu_cores_pct": round(max(cpu), 2) if cpu else None,
        "committed_tps": rates["xact_commit"], "rollback_tps": rates["xact_rollback"],
        "blocks_read_per_second": rates["blocks_read"], "blocks_hit_per_second": rates["blocks_hit"],
        "block_read_ms_per_second": rates["block_read_ms"],
        "sum_calls_per_second": rates["sum_calls"],
        "sum_blocks_read_per_second": rates["sum_blocks_read"],
        "sum_block_read_ms_per_second": rates["sum_block_read_ms"],
        "active_sessions_mean": round(sum(sample["active_sessions"] for sample in in_window)
                                      / len(in_window), 2) if in_window else None,
        "io_waiting_sample_pct": round(100 * sum(sample["io_waiting_sessions"] > 0 for sample in in_window)
                                      / len(in_window), 2) if in_window else None,
        "active_sum_sample_pct": round(100 * sum(sample["active_sum_sessions"] > 0 for sample in in_window)
                                      / len(in_window), 2) if in_window else None,
        "template_vacuum_samples": sum(sample["template_vacuum_workers"] > 0 for sample in vacuum_samples)
        if vacuum_samples else None,
        "database_vacuum_samples": sum(sample["database_vacuum_workers"] > 0 for sample in vacuum_samples)
        if vacuum_samples else None,
    }


def summarize_webhooks(case, seconds):
    start = case["window_start"]
    end = start + seconds
    with (Path(case["directory"]) / "webhook-inbox.csv").open(encoding="utf-8") as source:
        events = list(csv.DictReader(source))
    received = [event for event in events if start <= float(event["received_at"]) < end]
    applied = [event for event in received if event["applied"] == "True"]
    pending = sum(float(event["received_at"]) < end and
                  (not event["processed_at"] or float(event["processed_at"]) >= end) for event in events)
    applied_by_end = sum(float(event["processed_at"]) < end for event in applied)
    elapsed = sorted((float(event["processed_at"]) - float(event["received_at"])) * 1000 for event in applied)
    return {
        "mode": case["mode"], "stats_rps": case["stats_rps"],
        "api_window_seconds": round(seconds, 3),
        "received_unique": len(received),
        "applied_by_window_end": applied_by_end,
        "inbox_pending_at_window_end": pending,
        "window_arrivals_not_applied_by_end": len(received) - applied_by_end,
        "closed_without_payout_success_at_collection": sum(bool(event["processed_at"]) and
                                                          event["applied"] != "True" for event in received),
        "applied_at_collection": len(applied),
        "receipt_to_applied_p95_ms": nearest_rank(elapsed, 0.95),
    }


def summarize_api(case, windows, rates, deadline_ms, interval_seconds=30, *, seller_rows=None):
    # Attribute a request to its arrival, including failures that finish after the batch ends.
    def counters():
        return {"latencies": [], "success": [], "new": [], "replay": [], "errors": 0, "timeouts": 0,
                "dropped": 0, "markers": 0, "over_budget": 0}

    start = case["window_start"]
    duration = windows["entire"]
    intervals = {
        offset: min(interval_seconds, duration - offset) for offset in range(0, ceil(duration), interval_seconds)
    }
    spans = {**windows, **intervals}
    buckets = {(label, endpoint, None): counters() for label in spans for endpoint in rates if rates[endpoint]}
    with gzip.open(Path(case["directory"]) / "k6.json.gz", "rt", encoding="utf-8") as points:
        for line in points:
            record = json.loads(line)
            metric = record["metric"]
            if record["type"] != "Point" or metric not in (
                "settlement_request_elapsed_ms", "settlement_requests_started", "dropped_iterations"
            ):
                continue
            point = record["data"]
            tags = point["tags"]
            endpoint = tags["scenario"]
            value = point["value"]
            arrival = parse_timestamp(point["time"]).timestamp()
            if metric == "settlement_request_elapsed_ms":
                arrival -= value / 1000
            if not start <= arrival < start + duration:
                continue
            offset = int((arrival - start) // interval_seconds) * interval_seconds
            labels = [label for label, seconds in windows.items() if arrival < start + seconds]
            selected_buckets = [buckets[label, endpoint, None] for label in [*labels, offset]]
            tier = tags.get("seller_tier")
            if seller_rows is not None and endpoint == "statistics" and tier:
                for label in labels:
                    key = (label, endpoint, tier)
                    if key not in buckets:
                        buckets[key] = counters()
                    selected_buckets.append(buckets[key])
            for bucket in selected_buckets:
                if metric == "dropped_iterations":
                    bucket["dropped"] += int(value)
                elif metric == "settlement_requests_started":
                    bucket["markers"] += int(value)
                else:
                    bucket["latencies"].append(value)
                    bucket["over_budget"] += value > deadline_ms
                    if tags["outcome"] == "success":
                        bucket["success"].append(value)
                        if "delivery" in tags:
                            bucket[tags["delivery"]].append(value)
                    else:
                        bucket["errors"] += 1
                        bucket["timeouts"] += tags.get("error_code") == "1050"

    result = []
    for (label, endpoint, tier), bucket in buckets.items():
        seconds = spans[label]
        all_times = sorted(bucket["latencies"])
        if tier is None and label == "entire" and not all_times and not bucket["dropped"] and seconds * rates[endpoint] >= 2:
            raise ValueError(f"No k6 observations for {case['mode']} {label} {endpoint}. Check time alignment.")
        success = sorted(bucket["success"])
        within_deadline = sum(ms <= deadline_ms for ms in success)
        row = {
            "mode": case["mode"], "stats_rps": case["stats_rps"], "window": "interval" if isinstance(label, int) else label,
            "offset_seconds": label if isinstance(label, int) else 0, "endpoint": endpoint,
            "window_seconds": round(seconds, 3), "offered_rps": rates[endpoint], "start_markers": bucket["markers"],
            "observed_requests": len(all_times), "success": len(success), "errors": bucket["errors"],
            "client_timeouts": bucket["timeouts"], "dropped_iterations": bucket["dropped"],
            "successful_rps": round(len(success) / seconds, 3), "p95_ms": nearest_rank(all_times, 0.95),
            "p99_ms": nearest_rank(all_times, 0.99), "success_p95_ms": nearest_rank(success, 0.95),
            "deadline_ms": deadline_ms, "over_deadline": bucket["over_budget"],
            "successful_within_deadline": within_deadline, "within_deadline_rps": round(within_deadline / seconds, 3),
            "new_p95_ms": nearest_rank(sorted(bucket["new"]), 0.95),
            "replay_p95_ms": nearest_rank(sorted(bucket["replay"]), 0.95),
        }
        if tier is None:
            result.append(row)
        else:
            seller_rows.append({
                "seller_tier": tier,
                **{key: value for key, value in row.items() if key not in
                   ("offered_rps", "dropped_iterations", "new_p95_ms", "replay_p95_ms")},
            })
    return result


def compare_with_idle(rows):
    baseline = {row["endpoint"]: row for row in rows if row["mode"] == "idle"}
    result = []
    for row in rows:
        ref = baseline[row["endpoint"]]
        if row is ref:
            continue
        result.append({
            "repetition": row["repetition"], "stats_rps": row["stats_rps"], "mode": row["mode"],
            "endpoint": row["endpoint"], "seconds": row["window_seconds"],
            "idle_p95_ms": ref["p95_ms"], "batch_p95_ms": row["p95_ms"],
            "delta_p95_ms": round(row["p95_ms"] - ref["p95_ms"], 2)
            if None not in (row["p95_ms"], ref["p95_ms"]) else None,
            "delta_successful_rps": round(row["successful_rps"] - ref["successful_rps"], 3),
            "delta_over_deadline": row["over_deadline"] - ref["over_deadline"],
            "idle_errors": ref["errors"], "batch_errors": row["errors"],
            "idle_dropped": ref["dropped_iterations"], "batch_dropped": row["dropped_iterations"],
        })
    return result

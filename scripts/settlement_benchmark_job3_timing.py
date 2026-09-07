"""Analyze Job 3 dispatch timings on the JVM's monotonic clock."""

import math
import re
import statistics

from settlement_benchmark_report import write_csv


READER = re.compile(
    r"\[PAYOUT_READ\] elapsedNs=\d+ found=\w+ batchId=(\S+) startedNs=(-?\d+) readyNs=(-?\d+) "
    r"cursorNs=(\d+) prepareNs=(\d+) candidates=(\d+)"
)
HTTP = re.compile(
    r"\[PAYOUT_HTTP\] elapsedMs=\d+ batchId=(\S+) outcome=\S+ code=\S+ "
    r"startedNs=(-?\d+) completedNs=(-?\d+) claimStartedNs=(-?\d+) claimFinishedNs=(-?\d+) "
    r"pacerStartedNs=(-?\d+) pacerAcquiredNs=(-?\d+) pacerFinishedNs=(-?\d+)"
)
WRITER = re.compile(
    r"\[PAYOUT_WRITER\] batchId=(\S+) waitNs=(\d+) writeNs=(\d+) committedNs=-?\d+ outcome=\S+"
)
GAP_PHASES = ("before_reader", "reader", "worker_wait", "db_claim", "pacer_lock", "pacer_interval", "other")


def milliseconds(nanos):
    return round(nanos / 1_000_000, 3)


def duration_metrics(name, samples):
    ordered = sorted(samples)
    return {
        f"{name}_total_ms": milliseconds(sum(ordered)) if ordered else None,
        f"{name}_p50_ms": milliseconds(statistics.median(ordered)) if ordered else None,
        f"{name}_p95_ms": milliseconds(ordered[math.ceil(len(ordered) * .95) - 1]) if ordered else None,
        f"{name}_max_ms": milliseconds(ordered[-1]) if ordered else None,
    }


def request_gap(previous_start, start, intervals):
    total = start - previous_start
    # Clip the next request's preparation phases to the gap between HTTP starts.
    # Work already finished before the previous HTTP start is outside this gap.
    parts = {
        phase: max(0, min(end, start) - max(begin, previous_start))
        for phase, (begin, end) in intervals.items()
    }
    parts["other"] = total - sum(parts.values())
    return {"total": total, **parts}


def dispatch_timing_metrics(log, workers, directory):
    reader_events = [(batch_id, *map(int, values)) for batch_id, *values in READER.findall(log)]
    reader_by_id = {event[0]: event[1:] for event in reader_events}
    requests = [(batch_id, *map(int, values)) for batch_id, *values in HTTP.findall(log)]
    requests.sort(key=lambda row: row[1])
    writer_by_id = {batch_id: (int(wait), int(write)) for batch_id, wait, write in WRITER.findall(log)}
    phase_samples = {
        "reader_cursor": [event[3] for event in reader_events],
        "reader_prepare_transaction": [event[4] for event in reader_events if event[4]],
        "worker_wait": [], "dispatch_db_claim": [], "dispatch_pacer_lock_wait": [],
        "dispatch_pacer_interval_wait": [], "http_request": [],
        "writer_wait": [], "writer_save": [],
    }
    gaps = {"within_chunk": [], "between_chunks": []}
    rows = []
    for index, request in enumerate(requests):
        batch_id, started, completed, claim_start, claim_done, pacer_start, pacer_acquired, pacer_done = request
        read = reader_by_id.get(batch_id)
        if read is None or batch_id not in writer_by_id:
            continue
        read_start, ready, cursor, prepare, candidates = read
        worker_start = min(claim_start, pacer_start)
        if not (read_start <= ready <= worker_start
                and claim_start <= claim_done <= started
                and pacer_start <= pacer_acquired <= pacer_done <= started <= completed
                and (claim_done <= pacer_start or pacer_done <= claim_start)):
            continue
        writer_wait, write = writer_by_id[batch_id]
        durations = {
            "worker_wait": worker_start - ready, "dispatch_db_claim": claim_done - claim_start,
            "dispatch_pacer_lock_wait": pacer_acquired - pacer_start,
            "dispatch_pacer_interval_wait": pacer_done - pacer_acquired, "http_request": completed - started,
            "writer_wait": writer_wait, "writer_save": write,
        }
        for name, duration in durations.items():
            phase_samples[name].append(duration)
        row = {
            "batch_id": batch_id, "http_order": index + 1, "candidates": candidates,
            "reader_start_ns": read_start, "reader_ready_ns": ready, "http_start_ns": started,
            "reader_total_ms": milliseconds(ready - read_start), "reader_cursor_ms": milliseconds(cursor),
            "reader_prepare_transaction_ms": milliseconds(prepare),
            **{f"{name}_ms": milliseconds(value) for name, value in durations.items()},
            "gap_kind": "", "http_start_gap_ms": None, **{f"gap_{name}_ms": None for name in GAP_PHASES},
        }
        if index:
            kind = "within_chunk" if index % workers else "between_chunks"
            previous_start = requests[index - 1][1]
            gap = request_gap(previous_start, started, {
                "before_reader": (previous_start, read_start), "reader": (read_start, ready),
                "worker_wait": (ready, worker_start), "db_claim": (claim_start, claim_done),
                "pacer_lock": (pacer_start, pacer_acquired), "pacer_interval": (pacer_acquired, pacer_done),
            })
            gaps[kind].append(gap)
            row.update(gap_kind=kind, http_start_gap_ms=milliseconds(gap["total"]),
                       **{f"gap_{name}_ms": milliseconds(gap[name]) for name in GAP_PHASES})
        rows.append(row)

    write_csv(directory / "payout-phases.csv", rows)
    metrics = {"timed_posts": len(rows), "reader_candidates": sum(event[5] for event in reader_events)}
    for name, samples in phase_samples.items():
        metrics.update(duration_metrics(name, samples))
    for kind, samples in gaps.items():
        metrics[f"{kind}_gap_count"] = len(samples)
        metrics.update(duration_metrics(f"{kind}_gap", [gap["total"] for gap in samples]))
        for name in GAP_PHASES:
            metrics[f"{kind}_gap_{name}_total_ms"] = milliseconds(sum(gap[name] for gap in samples)) if samples else None
    return metrics

"""Defer index maintenance during the mixed-workload fixture load."""

from contextlib import contextmanager
import json
from threading import Event, Thread
import subprocess
import time

from settlement_benchmark_job1 import save_json


SEED_INDEXES = """
    SELECT coalesce(json_agg(json_build_object(
        'name', i.relname,
        'definition', pg_get_indexdef(i.oid),
        'constraint', pg_get_constraintdef(c.oid),
        'valid', x.indisvalid AND x.indisready,
        'drop', CASE WHEN c.oid IS NULL THEN format('DROP INDEX %I.%I', n.nspname, i.relname)
                     ELSE format('ALTER TABLE %I.%I DROP CONSTRAINT %I', n.nspname, t.relname, c.conname) END,
        'create', CASE WHEN c.oid IS NULL THEN pg_get_indexdef(i.oid)
                       ELSE format('ALTER TABLE %I.%I ADD CONSTRAINT %I %s',
                           n.nspname, t.relname, c.conname, pg_get_constraintdef(c.oid)) END
    ) ORDER BY t.relname, i.relname), '[]'::json)
    FROM pg_index x
    JOIN pg_class t ON t.oid = x.indrelid
    JOIN pg_class i ON i.oid = x.indexrelid
    JOIN pg_namespace n ON n.oid = t.relnamespace
    LEFT JOIN pg_constraint c ON c.conindid = i.oid AND c.conrelid = t.oid AND c.contype IN ('p', 'u', 'x')
    WHERE n.nspname = 'public'
      AND t.relname IN ('settlement_targets', 'settlement_target_calculations');
"""


@contextmanager
def defer_seed_indexes(benchmark, directory):
    if benchmark.sql("""
        SELECT current_database() = 'settlement_benchmark' AND current_user = 'benchmark'
           AND NOT EXISTS (SELECT 1 FROM public.settlement_targets)
           AND NOT EXISTS (SELECT 1 FROM public.settlement_target_calculations);
        """) != "t":
        raise ValueError("Deferred indexing requires empty tables in the local settlement benchmark database.")

    indexes = json.loads(benchmark.sql(SEED_INDEXES))
    if not indexes or not all(index["valid"] for index in indexes):
        raise ValueError("Expected a valid index layout before the seed.")
    save_json(directory / "seed-indexes-before.json", indexes)
    benchmark.sql("BEGIN;\n" + ";\n".join(index["drop"] for index in indexes) + ";\nCOMMIT;")

    yield

    print(f"  Building {len(indexes)} indexes and constraints on the seeded tables", flush=True)
    started = time.monotonic()
    benchmark.sql(
        "BEGIN;\nSET LOCAL maintenance_work_mem = '512MB';\n"
        + ";\n".join(index["create"] for index in indexes) + ";\nCOMMIT;"
    )
    rebuilt = json.loads(benchmark.sql(SEED_INDEXES))
    save_json(directory / "seed-indexes-after.json", rebuilt)
    if rebuilt != indexes:
        raise ValueError("The index layout after the bulk load differs from the initial benchmark layout.")
    elapsed = round((time.monotonic() - started) * 1000)
    save_json(directory / "seed-index-timing.json", {"indexes": len(indexes), "elapsed_ms": elapsed})
    print(f"  Restored and verified index layout in {elapsed / 1000:.1f}s", flush=True)


@contextmanager
def report_seed_progress(benchmark):
    stop = Event()

    def report():
        while not stop.wait(60):
            try:
                status = benchmark.sql("""
                    SELECT concat(
                        round(extract(epoch FROM clock_timestamp() - xact_start)), 's since transaction start',
                        ' | ', coalesce(wait_event_type || '/' || wait_event, 'active'),
                        ' | ', left(regexp_replace(query, '[[:space:]]+', ' ', 'g'), 180)
                    )
                    FROM pg_stat_activity
                    WHERE datname = 'settlement_benchmark' AND pid <> pg_backend_pid()
                      AND state = 'active' AND xact_start IS NOT NULL
                    ORDER BY xact_start LIMIT 1;
                    """, database="postgres", timeout=5)
            except (OSError, RuntimeError, subprocess.SubprocessError) as error:
                print(f"  Could not read seed progress: {error}", flush=True)
                continue
            if status:
                print(f"  Seed progress: {status}", flush=True)

    monitor = Thread(target=report, name="job2-seed-progress", daemon=True)
    monitor.start()
    try:
        yield
    finally:
        stop.set()
        monitor.join()

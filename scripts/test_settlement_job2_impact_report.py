import csv
from datetime import datetime, timezone
import gzip
import json
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest

from settlement_job2_impact_report import ACQUIRE_BUCKET_MS, summarize_api, summarize_pool, summarize_webhooks


class ImpactReportTest(unittest.TestCase):

    def setUp(self):
        temporary = TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.directory = Path(temporary.name)
        self.case = {"mode": "idle", "stats_rps": 1, "directory": self.directory, "window_start": 100}

    def test_arrival_window_includes_late_timeout_and_records_unissued_traffic(self):
        def point(metric, at, value, **tags):
            return {"type": "Point", "metric": metric, "data": {
                "time": datetime.fromtimestamp(at, timezone.utc).isoformat(), "value": value,
                "tags": {"scenario": "statistics", **tags}
            }}

        records = [
            point("settlement_request_elapsed_ms", 101, 2000, outcome="success"),  # started in warm-up
            point("settlement_request_elapsed_ms", 102, 1000, outcome="success"),
            point("dropped_iterations", 106, 1),
            point("settlement_request_elapsed_ms", 119, 10000, outcome="error", error_code="1050"),
            point("settlement_request_elapsed_ms", 111, 500, outcome="success"),  # started after Job end
        ]
        with gzip.open(self.directory / "k6.json.gz", "wt", encoding="utf8") as data:
            for record in records:
                data.write(json.dumps(record) + "\n")

        rows = summarize_api(self.case, {"common": 8, "entire": 10}, {"statistics": 1}, 5000, 5)
        common, entire = rows[:2]
        self.assertEqual((common["observed_requests"], common["dropped_iterations"]), (1, 1))
        self.assertEqual((entire["success"], entire["errors"], entire["client_timeouts"]), (1, 1, 1))
        self.assertEqual((entire["over_deadline"], entire["p95_ms"]), (1, 10000))
        self.assertEqual([(r["offset_seconds"], r["observed_requests"]) for r in rows[2:]], [(0, 1), (5, 1)])

    def test_webhook_counts_actual_payout_and_carries_backlog_across_window_start(self):
        with (self.directory / "webhook-inbox.csv").open("w", newline="") as data:
            writer = csv.writer(data)
            writer.writerow(["received_at", "processed_at", "applied"])
            writer.writerows([(99, "", False), (101, 103, True), (102, 103, False), (104, 112, True)])
        row = summarize_webhooks(self.case, 10)
        self.assertEqual(row["received_unique"], 3)
        self.assertEqual(row["applied_by_window_end"], 1)
        self.assertEqual(row["inbox_pending_at_window_end"], 2)
        self.assertEqual(row["closed_without_payout_success_at_collection"], 1)
        self.assertEqual(row["receipt_to_applied_p95_ms"], 8000)

    def test_pool_counters_use_one_snapshot_at_the_boundary_between_windows(self):
        with (self.directory / "hikari-samples.csv").open("w", newline="") as data:
            buckets = [f"acquire_le_{ms}ms" for ms in ACQUIRE_BUCKET_MS]
            writer = csv.writer(data)
            writer.writerow(["time", "max", "active", "pending", "acquire_count", "acquire_seconds",
                             "usage_count", "usage_seconds", "timeouts", *buckets])
            writer.writerow([99, 10, 0, 0, 0, 0, 0, 0, 0, *([0] * len(buckets))])
            writer.writerow([109, 10, 0, 0, 2, 0.01, 2, 0.01, 0, *([2] * len(buckets))])
            # Two additional waits were first observed after the boundary, including one timeout.
            writer.writerow([111, 10, 10, 2, 4, 6.01, 3, 0.02, 1, *([2] * len(buckets))])
            writer.writerow([119, 10, 0, 0, 4, 6.01, 3, 0.02, 1, *([2] * len(buckets))])

        first = summarize_pool(self.case, 10)
        second = summarize_pool({**self.case, "window_start": 110}, 10)
        self.assertEqual((first["acquires"], first["acquire_over_500ms"], first["timeouts"]), (2, 0, 0))
        self.assertEqual((second["acquires"], second["acquire_over_500ms"], second["timeouts"]), (2, 2, 1))


if __name__ == "__main__":
    unittest.main()

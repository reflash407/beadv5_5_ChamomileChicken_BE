#!/usr/bin/env python3
"""Seed only the PostgreSQL database used by the settlement benchmark Compose project."""

import argparse
import json
import math
from pathlib import Path
import re
import subprocess
from datetime import date, datetime, timedelta, timezone


ROOT = Path(__file__).resolve().parents[1]
SEED_SQL = ROOT / "service/settlement/api/src/main/resources/benchmark/settlement-seed.sql"
SEOUL = timezone(timedelta(hours=9))
MAX_INT = 2_147_483_647


def build_plan(args):
    if not re.fullmatch(r"(?:[0-9]{2}|[0-9]{4})-[0-9]{2}", args.month):
        raise ValueError("Use --month YYYY-MM or YY-MM.")
    year, month = map(int, args.month.split("-"))
    if len(args.month) == 5:
        year += 2000
    target = date(year, month, 1)
    if target >= datetime.now(SEOUL).date().replace(day=1):
        raise ValueError("The target month must be closed in Asia/Seoul for Job 2.")
    previous = (target - timedelta(days=1)).replace(day=1)

    if not re.fullmatch(r"[0-9]+:[0-9]+", args.ratio):
        raise ValueError("Use --ratio PAYMENT:REFUND, for example 8:1.")
    payment_weight, refund_weight = map(int, args.ratio.split(":"))
    if not 0 <= refund_weight <= payment_weight or payment_weight == 0:
        raise ValueError("Payment weight must be positive and at least the refund weight.")
    if args.rows_per_month is not None:
        refunds = args.rows_per_month * refund_weight // (payment_weight + refund_weight)
        payments = args.rows_per_month - refunds
    else:
        payments = args.payments_per_month
        refunds = payments * refund_weight // payment_weight
    if not 1 <= payments or payments + refunds > MAX_INT:
        raise ValueError("Monthly payments must be positive and total rows must fit a PostgreSQL integer.")

    if args.previous_rows is None:
        previous_payments, previous_refunds = payments, refunds
    else:
        previous_refunds = args.previous_rows * refund_weight // (payment_weight + refund_weight)
        previous_payments = args.previous_rows - previous_refunds
    if not 1 <= previous_payments or previous_payments + previous_refunds > MAX_INT:
        raise ValueError("Previous monthly payments must be positive and total rows must fit a PostgreSQL integer.")

    sellers = args.sellers if args.sellers is not None else min(10_000, payments, previous_payments)
    if not 1 <= sellers <= payments:
        raise ValueError("Sellers must be between 1 and the monthly payment count.")
    if not 0 <= args.new_seller_percent <= 99 or not 0 <= args.cross_month_refund_percent <= 100:
        raise ValueError("New seller percent must be 0–99 and cross-month refund percent 0–100.")
    if not 0 <= args.seed <= MAX_INT:
        raise ValueError("Seed must be a non-negative PostgreSQL integer.")
    new_sellers = sellers * args.new_seller_percent // 100
    previous_new_sellers = (sellers - new_sellers) * new_sellers // sellers
    if sellers - new_sellers > previous_payments:
        raise ValueError("The previous month must have at least one payment per established seller.")
    cross_month = refunds * args.cross_month_refund_percent // 100
    if previous_refunds + cross_month > previous_payments:
        raise ValueError("There are not enough uncancelled prior payments for these cross-month refunds.")

    return {
        "previous_month": previous.isoformat(),
        "target_month": target.isoformat(),
        "payments_per_month": payments,
        "refunds_per_month": refunds,
        "previous_payments": previous_payments,
        "previous_refunds": previous_refunds,
        "cross_month_refunds": cross_month,
        "seller_count": sellers,
        "new_seller_count": new_sellers,
        "previous_new_seller_count": previous_new_sellers,
        "seed": args.seed,
        "refund_stride": refund_stride(payments),
        "previous_refund_stride": refund_stride(previous_payments),
    }


def refund_stride(payments):
    # A coprime stride gives a permutation without keeping a list of IDs.
    stride = 104729
    while math.gcd(stride, payments) != 1:
        stride += 1
    return stride


def add_distribution_arguments(parser, *, sellers_nargs=None):
    parser.add_argument("--ratio", default="8:1", help="Payment to refund ratio. Default: 8:1.")
    parser.add_argument("--sellers", type=int, nargs=sellers_nargs,
                        help="Target month seller counts." if sellers_nargs else
                        "Target month sellers. Default: at most 10,000.")
    parser.add_argument("--new-seller-percent", type=int, default=10)
    parser.add_argument("--cross-month-refund-percent", type=int, default=20)
    parser.add_argument("--seed", type=int, default=202606)


def seed_command(compose_command, plan):
    return [
        *compose_command, "exec", "-T", "settlement-db",
        "psql", "-X", "-v", "ON_ERROR_STOP=1", "-U", "benchmark", "-d", "settlement_benchmark",
        "-v", f"seed_plan={json.dumps(plan)}",
    ]


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--month", required=True, help="Measured month in YYYY-MM or YY-MM.")
    counts = parser.add_mutually_exclusive_group(required=True)
    counts.add_argument("--rows-per-month", type=int, help="Total payment and refund targets in each month.")
    counts.add_argument("--payments-per-month", type=int, help="Payment targets in each month, before adding refunds.")
    parser.add_argument("--previous-rows", type=int, help="Total previous month targets. Defaults to the target month count.")
    add_distribution_arguments(parser)
    parser.add_argument("--project-name", default="jabaclass-benchmark")
    parser.add_argument("--dry-run", action="store_true", help="Print the planned counts without connecting to Docker.")
    args = parser.parse_args()
    if not re.fullmatch(r"jabaclass-benchmark(?:-[a-z0-9][a-z0-9_-]*)?", args.project_name):
        parser.error("Use the benchmark Compose project name or a jabaclass-benchmark-* test project.")

    try:
        plan = build_plan(args)
    except (ValueError, OverflowError) as error:
        parser.error(str(error))
    print(json.dumps(plan, indent=2), flush=True)
    if args.dry_run:
        return 0

    compose_command = [
        "docker", "compose", "-f", str(ROOT / "docker-compose.benchmark.yml"),
        "--project-name", args.project_name,
    ]
    command = seed_command(compose_command, plan)
    try:
        sql = "\\timing on\nBEGIN;\nSELECT set_config('benchmark.seed_plan', :'seed_plan', true) \\gset\n"
        sql += SEED_SQL.read_text(encoding="utf-8").replace("benchmark_seed_target_rows", "public.settlement_targets")
        sql += """
            SELECT settlement_month,
                   count(*) FILTER (WHERE target_type = 'PAYMENT') AS payments,
                   count(*) FILTER (WHERE target_type = 'REFUND') AS refunds,
                   count(*) FILTER (WHERE calculation_status = 'PENDING') AS pending,
                   count(*) FILTER (WHERE calculation_status = 'CALCULATED') AS calculated
            FROM public.settlement_targets
            GROUP BY settlement_month
            ORDER BY settlement_month;
            COMMIT;
        """
        return subprocess.run(command, cwd=ROOT, input=sql, text=True, check=False).returncode
    except FileNotFoundError:
        parser.exit(1, "Docker Compose or the seed SQL file is missing.\n")


if __name__ == "__main__":
    raise SystemExit(main())

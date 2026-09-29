-- Keep the original dates and completed targets of the sampled historical sellers.
CREATE TABLE public.benchmark_job2_stats_sellers AS
WITH selected AS (
    SELECT s.id AS settlement_id, s.seller_id, s.settlement_month,
           md5(s.seller_id::text || (current_setting('benchmark.seed_plan')::jsonb ->> 'seed')) AS sample_key
    FROM public.settlements s
    CROSS JOIN benchmark_job1_previous_month history
    WHERE s.settlement_month = history.month_key
      AND s.status = 'CREATED' AND s.calculation_count > 0
    ORDER BY sample_key, s.seller_id
    LIMIT (current_setting('benchmark.seed_plan')::jsonb ->> 'shared_db_stats_sellers')::integer
), ranked AS (
    SELECT *, row_number() OVER (ORDER BY sample_key, seller_id) AS position
    FROM selected
), assigned AS (
    SELECT settlement_id, seller_id, settlement_month,
           CASE WHEN position % 50 = 1 THEN 'large'
                WHEN position % 5 = 2 THEN 'active' ELSE 'standard' END AS seller_tier
    FROM ranked
)
SELECT assigned.*, workload.class_count, workload.min_sales, workload.sales_variation
FROM assigned
JOIN (VALUES
    ('standard', 3, 8, 32),
    ('active', 8, 80, 160),
    ('large', 16, 2500 + coalesce(
        (current_setting('benchmark.seed_plan')::jsonb ->> 'shared_db_large_seller_extra_monthly_sales')::bigint, 0
    ), 1500)
) AS workload(seller_tier, class_count, min_sales, sales_variation) USING (seller_tier);

-- The original-payment lookups are complete. The runner creates the final index layout after loading.
DROP INDEX public.benchmark_seed_target_id_idx, public.benchmark_seed_target_payment_idx;

-- Seed the three calendar months that the seller statistics deployment will read.
CREATE TEMP TABLE benchmark_job2_history_months ON COMMIT DROP AS
SELECT starts.start_date, to_char(starts.start_date, 'YYYY-MM') AS month_key,
       (starts.start_date + interval '1 month')::date AS end_date,
       md5('benchmark-job2:completed:' || to_char(starts.start_date, 'YYYY-MM'))::uuid AS run_id
FROM benchmark_seed_config cfg
CROSS JOIN generate_series(0, 2) AS months(months_ago)
CROSS JOIN LATERAL (
    SELECT (cfg.previous_month - months.months_ago * interval '1 month')::date AS start_date
) starts;

INSERT INTO public.settlement_calculation_runs (
    id, kind, settlement_month, business_date, input_from_at, input_cutoff_at, completed
)
SELECT run_id, 'DAILY', month_key, end_date - 1,
       start_date::timestamp AT TIME ZONE 'Asia/Seoul',
       end_date::timestamp AT TIME ZONE 'Asia/Seoul', true
FROM benchmark_job2_history_months;

UPDATE public.settlement_target_calculations c
SET calculation_run_id = history.run_id
FROM benchmark_job2_stats_sellers sample
JOIN benchmark_job2_history_months history ON history.month_key = sample.settlement_month
WHERE c.settlement_id = sample.settlement_id;

CREATE TEMP TABLE benchmark_job2_history_transactions ON COMMIT DROP AS
WITH payments AS (
    SELECT sample.seller_id, history.month_key, history.end_date, history.run_id, tx.key,
           CASE WHEN history.month_key = sample.settlement_month THEN sample.settlement_id
                ELSE md5('benchmark-job2:history-settlement:' || sample.seller_id || ':' || history.month_key)::uuid
           END AS settlement_id,
           md5('benchmark-job2:class:' || sample.seller_id || ':' || (1 + (activity.number - 1) % sample.class_count))::uuid
               AS product_id,
           ((history.start_date + ((hashtextextended(tx.key, 1) & 2147483647)
               % (history.end_date - history.start_date - 3))::integer)::timestamp
               + interval '10 hours') AT TIME ZONE 'Asia/Seoul' AT TIME ZONE 'UTC' AS paid_at,
           20000 + ((hashtextextended(tx.key, 2) & 2147483647) % 81) * 1000 AS sale_amount
    FROM benchmark_job2_stats_sellers sample
    CROSS JOIN benchmark_job2_history_months history
    CROSS JOIN LATERAL (
        SELECT 'benchmark-job2:history:' || sample.seller_id || ':' || history.month_key AS key
    ) series
    CROSS JOIN LATERAL generate_series(1, sample.min_sales
        + ((hashtextextended(series.key, 3) & 2147483647) % sample.sales_variation)::integer) AS activity(number)
    CROSS JOIN LATERAL (SELECT series.key || ':' || activity.number AS key) tx
), events AS (
    SELECT payments.*, 'PAYMENT' AS target_type, paid_at AS occurred_at, sale_amount AS amount
    FROM payments
    UNION ALL
    SELECT payments.*, 'REFUND', paid_at + interval '2 days', -(sale_amount / 2)
    FROM payments
    WHERE (hashtextextended(key, 4) & 2147483647) % 8 = 0
)
SELECT seller_id, month_key, end_date, run_id, settlement_id, product_id, target_type, occurred_at,
       md5(key || ':target:' || target_type)::uuid AS target_id,
       md5(key || ':event:' || target_type)::uuid AS event_id,
       md5(key || ':order')::uuid AS order_id,
       md5(key || ':payment')::uuid AS payment_id,
       CASE WHEN target_type = 'REFUND' THEN md5(key || ':refund')::uuid END AS refund_id,
       CASE WHEN target_type = 'REFUND' THEN md5(key || ':cancellation')::uuid END AS cancellation_id,
       CASE WHEN target_type = 'REFUND'
            THEN md5('benchmark-job2:history-calculation:' || md5(key || ':target:PAYMENT')::uuid)::uuid
       END AS original_payment_calculation_id,
       amount, amount * 0.05 AS fee
FROM events;

INSERT INTO public.settlements (
    id, created_at, updated_at, seller_id, settlement_month, original_amount,
    fee_amount, fee_rate, settlement_amount, calculation_count, status
)
SELECT settlement_id, end_date, end_date, seller_id, month_key,
       sum(amount), sum(fee), 0.05, sum(amount - fee), count(*), 'CREATED'
FROM benchmark_job2_history_transactions
GROUP BY settlement_id, end_date, seller_id, month_key
ON CONFLICT (seller_id, settlement_month) DO UPDATE
SET original_amount = settlements.original_amount + EXCLUDED.original_amount,
    fee_amount = settlements.fee_amount + EXCLUDED.fee_amount,
    fee_rate = coalesce(trunc((settlements.fee_amount + EXCLUDED.fee_amount)
        / nullif(settlements.original_amount + EXCLUDED.original_amount, 0), 4), 0),
    settlement_amount = settlements.settlement_amount + EXCLUDED.settlement_amount,
    calculation_count = settlements.calculation_count + EXCLUDED.calculation_count;

INSERT INTO public.settlement_targets (
    id, created_at, updated_at, source_event_id, source_operation_id, order_id, payment_id,
    order_cancellation_id, refund_id, product_id, seller_id, settlement_month,
    target_type, settlement_base_amount, occurred_at,
    calculation_status, calculation_completed_at, quantity, original_amount,
    seller_discount_amount, platform_discount_amount
)
SELECT target_id, occurred_at, occurred_at, event_id,
       CASE WHEN target_type = 'PAYMENT' THEN 'SALE:' || order_id ELSE 'REFUND:' || cancellation_id END,
       order_id, payment_id, cancellation_id, refund_id, product_id, seller_id, month_key,
       target_type, amount, occurred_at, 'CALCULATED', end_date, 1,
       CASE WHEN target_type = 'PAYMENT' THEN amount END, 0, 0
FROM benchmark_job2_history_transactions;

INSERT INTO public.settlement_target_calculations (
    id, created_at, updated_at, settlement_target_id, settlement_month, seller_id,
    settlement_base_amount, calculation_run_id, settlement_id, calculated_at, aggregated_at,
    fee_amount, net_amount, original_payment_target_calculation_id
)
SELECT md5('benchmark-job2:history-calculation:' || target_id)::uuid, end_date, end_date,
       target_id, month_key, seller_id, amount, run_id, settlement_id, end_date, end_date,
       fee, amount - fee, original_payment_calculation_id
FROM benchmark_job2_history_transactions;

-- Give each mock webhook its own in-flight payout for a previous-month settlement.
CREATE TEMP TABLE benchmark_job2_payouts ON COMMIT DROP AS
SELECT candidates.*,
       md5('benchmark-job2:payout-item:' || candidates.id)::uuid AS payout_item_id,
       ((row_number() OVER (ORDER BY candidates.id) - 1) / 100) AS batch_number
FROM (
    SELECT s.id, s.settlement_month, s.settlement_amount, cfg.target_month
    FROM public.settlements s
    CROSS JOIN benchmark_seed_config cfg
    CROSS JOIN benchmark_job1_previous_month history
    WHERE s.settlement_month = history.month_key
      AND s.status = 'CREATED' AND s.settlement_amount > 0
    ORDER BY s.id
    LIMIT (current_setting('benchmark.seed_plan')::jsonb ->> 'shared_db_webhook_fixtures')::integer
) candidates;

DO $$
BEGIN
    IF (SELECT count(*) FROM benchmark_job2_stats_sellers)
           <> (current_setting('benchmark.seed_plan')::jsonb ->> 'shared_db_stats_sellers')::integer THEN
        RAISE EXCEPTION 'Not enough historical sellers for the statistics workload';
    END IF;
    IF (SELECT count(*) FROM benchmark_job2_payouts)
           <> (current_setting('benchmark.seed_plan')::jsonb ->> 'shared_db_webhook_fixtures')::integer THEN
        RAISE EXCEPTION 'Not enough positive historic settlements for the webhook workload';
    END IF;
END $$;

INSERT INTO public.payout_batches (
    id, idempotency_key, request_payload, settlement_month, expected_payout_date,
    provider_scope, status, attempt_count
)
SELECT DISTINCT md5('benchmark-job2:payout-batch:' || batch_number)::uuid,
       'benchmark-job2:payout-batch:' || batch_number, '[]', settlement_month, target_month,
       (current_setting('benchmark.seed_plan')::jsonb ->> 'shared_db_provider_scope'), 'ACCEPTED', 1
FROM benchmark_job2_payouts;

INSERT INTO public.payout_items (
    id, batch_id, settlement_id, active_settlement_id, attempt_no, ref_payout_id,
    destination, amount, currency, expected_payout_date, status, retry_approved
)
SELECT payout_item_id,
       md5('benchmark-job2:payout-batch:' || batch_number)::uuid,
       id, id, 1, 'bench-' || md5(id::text), 'benchmark-destination',
       settlement_amount, 'KRW', target_month, 'PROCESSING', false
FROM benchmark_job2_payouts;

UPDATE public.settlements s
SET status = 'PENDING', transfer_operation_id = fixture.payout_item_id
FROM benchmark_job2_payouts fixture
WHERE s.id = fixture.id;

-- Build both references once in the template, outside all measurement windows.
CREATE TABLE benchmark_job2_expected_fees AS
SELECT c.settlement_id, coalesce((c.applied_fee_rate * 1000000)::bigint, -1) AS rate_micros,
       sum(c.settlement_base_amount) AS base_amount, sum(c.fee_amount) AS fee_amount,
       sum(c.net_amount) AS net_amount, count(*) AS transaction_count
FROM settlement_target_calculations c
WHERE c.settlement_month = (SELECT to_char(target_month, 'YYYY-MM') FROM benchmark_seed_config)
GROUP BY c.settlement_id, c.applied_fee_rate;

CREATE TABLE benchmark_job2_expected AS
SELECT settlement_id, sum(base_amount) AS gross, sum(fee_amount) AS fee,
       sum(net_amount) AS net, sum(transaction_count)::bigint AS items
FROM benchmark_job2_expected_fees
GROUP BY settlement_id;

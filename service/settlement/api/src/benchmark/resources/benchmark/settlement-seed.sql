SET LOCAL TIME ZONE 'UTC';

DO $$
BEGIN
    IF current_database() <> 'settlement_benchmark' OR current_user <> 'benchmark' THEN
        RAISE EXCEPTION 'Run this seed against the settlement-db benchmark database.';
    END IF;
END $$;

LOCK TABLE public.settlement_batch_locks, public.settlement_seller_profiles,
    public.settlement_targets, public.settlement_target_calculations, public.seller_grades,
    public.seller_promotions, public.settlements, public.payout_batches, public.payout_items
    IN SHARE ROW EXCLUSIVE MODE NOWAIT;

CREATE TEMP TABLE benchmark_seed_config ON COMMIT DROP AS
SELECT previous_month, target_month, payments_per_month AS target_payments, refunds_per_month AS target_refunds,
       previous_payments, previous_refunds, cross_month_refunds AS cross_month_count, seller_count, new_seller_count,
       coalesce(previous_new_seller_count,
                ((seller_count - new_seller_count)::bigint * new_seller_count / nullif(seller_count, 0))::integer)
           AS previous_new_seller_count,
       refund_stride AS target_stride, previous_refund_stride AS previous_stride, seed,
       coalesce(nullif(current_setting('benchmark.prepare_calculations', true), '')::boolean, false)
           AS prepare_calculations,
       'jaba-benchmark:' || seed AS key_prefix
FROM jsonb_to_record(current_setting('benchmark.seed_plan')::jsonb) AS plan(
    previous_month date, target_month date, payments_per_month integer, refunds_per_month integer,
    previous_payments integer, previous_refunds integer, cross_month_refunds integer, seller_count integer,
    new_seller_count integer, previous_new_seller_count integer, refund_stride bigint, previous_refund_stride bigint, seed bigint
);

DO $$
BEGIN
    IF EXISTS (
        SELECT 1 FROM benchmark_seed_config WHERE
            (target_month = date_trunc('month', target_month)::date
                AND previous_month = (target_month - INTERVAL '1 month')::date
                AND target_month < date_trunc('month', CURRENT_TIMESTAMP AT TIME ZONE 'Asia/Seoul')::date
                AND target_payments > 0 AND previous_payments > 0
                AND target_refunds BETWEEN 0 AND target_payments AND previous_refunds BETWEEN 0 AND previous_payments
                AND seller_count BETWEEN 1 AND target_payments AND new_seller_count BETWEEN 0 AND seller_count - 1
                AND previous_new_seller_count BETWEEN 0 AND seller_count - new_seller_count
                AND seller_count - new_seller_count <= previous_payments
                AND cross_month_count BETWEEN 0 AND target_refunds
                AND previous_refunds::bigint + cross_month_count <= previous_payments
                AND seed BETWEEN 0 AND 2147483647
                AND target_stride BETWEEN 1 AND 2147483647 AND previous_stride BETWEEN 1 AND 2147483647
                AND gcd(target_stride, target_payments::bigint) = 1
                AND gcd(previous_stride, previous_payments::bigint) = 1) IS NOT TRUE
    ) THEN
        RAISE EXCEPTION 'Invalid benchmark seed plan.';
    END IF;
END $$;

CREATE TEMP TABLE benchmark_seed_months ON COMMIT DROP AS
SELECT month_start,
       to_char(month_start, 'YYYY-MM') AS month_key,
       (month_start::timestamp AT TIME ZONE 'Asia/Seoul') AT TIME ZONE 'UTC' AS start_utc,
       ((month_start + INTERVAL '1 month') AT TIME ZONE 'Asia/Seoul') AT TIME ZONE 'UTC' AS end_utc,
       payment_count, refund_count, refund_stride
FROM benchmark_seed_config
CROSS JOIN LATERAL (
    VALUES (previous_month, previous_payments, previous_refunds, previous_stride),
           (target_month, target_payments, target_refunds, target_stride)
) AS months(month_start, payment_count, refund_count, refund_stride);

DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM public.settlement_batch_locks) THEN
        RAISE EXCEPTION 'The benchmark database has a batch lock. Seed a fresh benchmark database.';
    END IF;
    IF EXISTS (SELECT 1 FROM public.settlement_seller_profiles)
        OR EXISTS (SELECT 1 FROM public.settlement_targets)
        OR EXISTS (SELECT 1 FROM public.settlement_target_calculations)
        OR EXISTS (SELECT 1 FROM public.seller_grades)
        OR EXISTS (SELECT 1 FROM public.seller_promotions)
        OR EXISTS (SELECT 1 FROM public.settlements)
        OR EXISTS (SELECT 1 FROM public.payout_batches)
        OR EXISTS (SELECT 1 FROM public.payout_items) THEN
        RAISE EXCEPTION 'Benchmark data already exists. Seed a fresh benchmark database.';
    END IF;
    IF EXISTS (
        SELECT 1 FROM benchmark_seed_months AS month
        WHERE (
            SELECT count(*) FROM (
                SELECT dense_rank() OVER (ORDER BY policy.version DESC) AS version_rank
                FROM public.seller_grade_policies AS policy
                WHERE policy.applied_from <= month.start_utc
                  AND (policy.applied_to IS NULL OR policy.applied_to > month.start_utc)
                  AND policy.min_sales_amount <= 0
                  AND (policy.max_sales_amount IS NULL OR policy.max_sales_amount >= 0)
            ) AS applicable
            WHERE applicable.version_rank = 1
        ) <> 1
    ) THEN
        RAISE EXCEPTION 'Each month needs one highest-version seller grade policy covering zero sales. Start settlement and check the requested months.';
    END IF;
    IF (SELECT new_seller_count + previous_new_seller_count > 0 FROM benchmark_seed_config) AND NOT (
        SELECT count(*) = 1 AND min(duration_days) >= 30
        FROM public.settlement_promotions WHERE promotion_type = 'NEW_SELLER' AND active
    ) THEN
        RAISE EXCEPTION 'New sellers need one active NEW_SELLER promotion covering 30 days.';
    END IF;
END $$;

CREATE TEMP TABLE benchmark_seed_sellers ON COMMIT DROP AS
SELECT seller_number,
       md5(cfg.key_prefix || ':seller:' || seller_number)::uuid AS seller_id,
       seller_number > cfg.seller_count - cfg.new_seller_count AS newcomer,
       seller_number > cfg.seller_count - cfg.new_seller_count - cfg.previous_new_seller_count AS needs_promotion,
       CASE WHEN seller_number > cfg.seller_count - cfg.new_seller_count THEN
                current_month.start_utc + (
                    (hashtextextended(cfg.key_prefix || ':seller:' || seller_number, 11) & 2147483647)
                        % (48 * 86400) - 27 * 86400
                ) * INTERVAL '1 second'
            WHEN seller_number > cfg.seller_count - cfg.new_seller_count - cfg.previous_new_seller_count THEN
                previous_month.start_utc + (
                    (hashtextextended(cfg.key_prefix || ':seller:' || seller_number, 11) & 2147483647)
                        % (extract(epoch FROM (previous_month.end_utc - previous_month.start_utc))::bigint - 2)
                ) * INTERVAL '1 second'
            ELSE previous_month.start_utc - (
                    60 + (hashtextextended(cfg.key_prefix || ':seller:' || seller_number, 12) & 2147483647) % 306
                ) * INTERVAL '1 day'
       END AS registered_at
FROM benchmark_seed_config AS cfg
JOIN benchmark_seed_months AS current_month ON current_month.month_start = cfg.target_month
JOIN benchmark_seed_months AS previous_month ON previous_month.month_start = cfg.previous_month
CROSS JOIN LATERAL generate_series(1, cfg.seller_count) AS sellers(seller_number);

CREATE UNIQUE INDEX ON benchmark_seed_sellers (seller_number);

INSERT INTO public.settlement_seller_profiles (seller_id, registered_at)
SELECT seller_id, registered_at FROM benchmark_seed_sellers;

-- 과거에 발급된 정책을 섞어 현재 활성 정책과 다른 요율을 적용하는 결제도 만든다.
INSERT INTO public.settlement_promotions (
    id, created_at, updated_at, name, promotion_type, fee_rate, duration_days, active, application_type
)
SELECT md5(cfg.key_prefix || ':historical-new-seller-discount')::uuid,
       month.start_utc, month.start_utc, '벤치마크 신규 판매자 수수료 1%p 우대 이력',
       'NEW_SELLER', 0.01, 30, false, 'RATE_DISCOUNT'
FROM benchmark_seed_config AS cfg
JOIN benchmark_seed_months AS month ON month.month_start = cfg.previous_month
WHERE cfg.new_seller_count + cfg.previous_new_seller_count > 0;

INSERT INTO public.seller_promotions (id, created_at, updated_at, seller_id, promotion_id, started_at, ended_at, active)
SELECT md5(cfg.key_prefix || ':new-seller:' || seller.seller_id)::uuid, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP,
       seller.seller_id,
       CASE WHEN (hashtextextended(seller.seller_id::text, 13) & 1) = 0 THEN promotion.id
            ELSE md5(cfg.key_prefix || ':historical-new-seller-discount')::uuid END,
       seller.registered_at, seller.registered_at + INTERVAL '30 days' - INTERVAL '1 microsecond', true
FROM benchmark_seed_config AS cfg
CROSS JOIN benchmark_seed_sellers AS seller
JOIN public.settlement_promotions AS promotion ON promotion.promotion_type = 'NEW_SELLER' AND promotion.active
WHERE seller.needs_promotion;

WITH payment_keys AS (
    SELECT cfg.key_prefix, month.month_key, month.start_utc, month.end_utc, payment_number,
           cfg.prepare_calculations,
           cfg.key_prefix || ':' || month.month_key || ':' || payment_number AS payment_key,
           CASE WHEN month.month_start = cfg.previous_month THEN cfg.seller_count - cfg.new_seller_count
                ELSE cfg.seller_count END AS eligible_sellers
    FROM benchmark_seed_config AS cfg
    CROSS JOIN benchmark_seed_months AS month
    CROSS JOIN LATERAL generate_series(1, month.payment_count) AS payments(payment_number)
), payment_attributes AS (
    SELECT *,
           CASE WHEN payment_number <= eligible_sellers THEN payment_number
                ELSE 1 + floor(power(
                    ((hashtextextended(payment_key, 1) & 2147483647) / 2147483648.0)::double precision, 2.2
                ) * eligible_sellers)::integer END AS seller_number,
           1 + (hashtextextended(payment_key, 2) & 2147483647) % 3 AS quantity,
           (hashtextextended(payment_key, 3) & 2147483647) % 100 AS price_band,
           hashtextextended(payment_key, 4) & 2147483647 AS price_draw,
           md5(payment_key || ':order')::uuid AS order_id
    FROM payment_keys
), payment_amounts AS (
    SELECT *,
           quantity * CASE WHEN price_band < 55 THEN 30000 + price_draw % 170001
                           WHEN price_band < 90 THEN 200000 + price_draw % 800001
                           ELSE 1000000 + price_draw % 4000001 END AS original_amount
    FROM payment_attributes
), discounted_payments AS (
    SELECT payment_amounts.*, seller.seller_id,
           greatest(payment_amounts.start_utc, seller.registered_at) AS first_payment_at,
           CASE WHEN payment_number % 101 = 0 THEN original_amount
                ELSE trunc(original_amount * ((hashtextextended(payment_key, 5) & 2147483647) % 3) / 20.0, 2)
           END AS seller_discount,
           trunc(original_amount * ((hashtextextended(payment_key, 6) & 2147483647) % 3) / 20.0, 2)
               AS proposed_platform_discount
    FROM payment_amounts
    JOIN benchmark_seed_sellers AS seller USING (seller_number)
), payment_prices AS (
    SELECT *, original_amount - seller_discount AS seller_gross,
           least(proposed_platform_discount, original_amount - seller_discount) AS platform_discount
    FROM discounted_payments
), payment_tenders AS (
    SELECT *, CASE (hashtextextended(payment_key, 9) & 2147483647) % 5
               WHEN 0 THEN seller_gross - platform_discount
               WHEN 1 THEN least(seller_gross - platform_discount, trunc(original_amount / 4.0, 2))
               ELSE 0
           END AS deposit_paid
    FROM payment_prices
)
INSERT INTO benchmark_seed_target_rows (
    id, created_at, updated_at, source_event_id, source_operation_id,
    order_id, payment_id, product_id, seller_id, settlement_month,
    target_type, settlement_base_amount, occurred_at, calculation_status, calculation_completed_at,
    quantity, original_amount, seller_discount_amount, platform_discount_amount
)
SELECT md5(payment_key || ':target-payment')::uuid, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP,
       md5(payment_key || ':event-payment')::uuid, 'SALE:' || order_id, order_id,
       md5(payment_key || ':payment')::uuid,
       md5(key_prefix || ':product:' || seller_number || ':' || (payment_number % 50))::uuid,
       seller_id, month_key,
       'PAYMENT', original_amount - seller_discount,
       first_payment_at + ((hashtextextended(payment_key, 7) & 2147483647)
           % (extract(epoch FROM (end_utc - first_payment_at))::bigint - 1)) * INTERVAL '1 second',
       CASE WHEN prepare_calculations THEN 'CALCULATED' ELSE 'PENDING' END,
       CASE WHEN prepare_calculations THEN end_utc END,
       quantity, original_amount, seller_discount,
       seller_gross - deposit_paid - trunc(seller_gross - platform_discount - deposit_paid)
FROM payment_tenders;

-- Job 2 needs two lookup indexes to match refunds to their original payments.
DO $$
BEGIN
    IF (SELECT prepare_calculations FROM benchmark_seed_config) THEN
        CREATE INDEX benchmark_seed_target_id_idx ON benchmark_seed_target_rows (id);
        CREATE INDEX benchmark_seed_target_payment_idx ON benchmark_seed_target_rows (payment_id)
            WHERE target_type = 'PAYMENT';
        ANALYZE benchmark_seed_target_rows;
    END IF;
END $$;

WITH refund_ranges AS (
    SELECT previous_month AS refund_month, previous_month AS original_month,
           0 AS first_rank, previous_refunds AS count FROM benchmark_seed_config
    UNION ALL
    SELECT target_month, target_month, 0, target_refunds - cross_month_count FROM benchmark_seed_config
    UNION ALL
    SELECT target_month, previous_month, previous_refunds, cross_month_count FROM benchmark_seed_config
), refund_keys AS (
    SELECT refund_month.month_key, refund_month.start_utc, refund_month.end_utc, cfg.prepare_calculations,
           cfg.key_prefix || ':' || original_month.month_key || ':'
               || (1 + (refund_rank * original_month.refund_stride + cfg.seed) % original_month.payment_count)
               AS payment_key
    FROM refund_ranges AS bounds
    JOIN benchmark_seed_months AS refund_month ON refund_month.month_start = bounds.refund_month
    JOIN benchmark_seed_months AS original_month ON original_month.month_start = bounds.original_month
    CROSS JOIN benchmark_seed_config AS cfg
    CROSS JOIN LATERAL generate_series(bounds.first_rank, bounds.first_rank + bounds.count - 1) AS ranks(refund_rank)
), refund_rows AS (
    SELECT keys.*, payment.order_id, payment.payment_id, payment.product_id, payment.seller_id,
           payment.quantity, payment.settlement_base_amount, payment.occurred_at,
           payment.platform_discount_amount AS platform_discount,
           payment.settlement_base_amount - payment.platform_discount_amount AS customer_paid,
           payment.original_amount,
           md5(keys.payment_key || ':cancellation')::uuid AS cancellation_id,
           md5(keys.payment_key || ':refund')::uuid AS refund_id,
           greatest(keys.start_utc, payment.occurred_at + INTERVAL '1 second') AS first_refund_at
    FROM refund_keys AS keys
    JOIN benchmark_seed_target_rows AS payment ON payment.id = md5(keys.payment_key || ':target-payment')::uuid
), refund_tenders AS (
    SELECT refund_rows.*,
           CASE (hashtextextended(payment_key, 9) & 2147483647) % 5
               WHEN 0 THEN customer_paid
               WHEN 1 THEN least(customer_paid, trunc(original_amount / 4.0, 2))
               ELSE 0
           END AS deposit_paid
    FROM refund_rows
), refund_dates AS (
    SELECT *, first_refund_at + floor(
               (extract(epoch FROM end_utc - first_refund_at)) *
               power((hashtextextended(payment_key, 8) & 2147483647) / 2147483648.0, 2)
           ) * INTERVAL '1 second' AS refunded_at
    FROM refund_tenders
), cancellations AS (
    SELECT *, greatest(occurred_at + INTERVAL '1 second', refunded_at - (
               (hashtextextended(payment_key, 14) & 2147483647) % 1800
           ) * INTERVAL '1 second') AS requested_at,
           customer_paid - deposit_paid AS pg_paid
    FROM refund_dates
), cancellation_schedule AS (
    SELECT *, (requested_at AT TIME ZONE 'UTC' AT TIME ZONE 'Asia/Seoul')::date AS request_date,
           CASE (hashtextextended(payment_key, 15) & 2147483647) % 5
               WHEN 0 THEN 1
               WHEN 1 THEN 2 + (hashtextextended(payment_key, 16) & 1)::integer
               WHEN 2 THEN 4 + ((hashtextextended(payment_key, 16) & 2147483647) % 4)::integer
               ELSE 8 + ((hashtextextended(payment_key, 16) & 2147483647) % 23)::integer
           END AS lead_days
    FROM cancellations
), refund_policy AS (
    SELECT *, request_date + lead_days AS class_date
    FROM cancellation_schedule
), refund_amounts AS (
    -- OrderCancellation은 요청일과 수업일 사이의 일수로 RefundPolicy를 적용한다.
    SELECT *, CASE
               WHEN class_date - request_date > 7 THEN 1.0
               WHEN class_date - request_date > 3 THEN 0.8
               WHEN class_date - request_date > 1 THEN 0.5
               ELSE 0.2
           END AS refund_rate
    FROM refund_policy
), refund_components AS (
    SELECT *, trunc(pg_paid * refund_rate) AS pg_refund
    FROM refund_amounts
)
INSERT INTO benchmark_seed_target_rows (
    id, created_at, updated_at, source_event_id, source_operation_id, order_cancellation_id,
    order_id, payment_id, refund_id, product_id, seller_id, settlement_month,
    target_type, settlement_base_amount, occurred_at, calculation_status, calculation_completed_at, quantity
)
SELECT md5(payment_key || ':target-refund')::uuid, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP,
       md5(payment_key || ':event-refund')::uuid, 'REFUND:' || cancellation_id, cancellation_id,
       order_id, payment_id, refund_id, product_id, seller_id, month_key, 'REFUND',
       -(pg_refund + least(deposit_paid, greatest(0, trunc(customer_paid * refund_rate, 2) - pg_refund))
           + trunc(platform_discount * refund_rate, 2)),
       refunded_at, CASE WHEN prepare_calculations THEN 'CALCULATED' ELSE 'PENDING' END,
       CASE WHEN prepare_calculations THEN end_utc END, quantity
FROM refund_components;

-- 측정 전에 월별 등급을 고정한다. 전월 이전의 집계 매출은 시드 범위 밖이라 0원이다.
WITH previous_sales AS (
    SELECT target.seller_id, greatest(sum(target.settlement_base_amount), 0) AS amount
    FROM benchmark_seed_target_rows AS target
    JOIN benchmark_seed_config AS cfg ON target.settlement_month = to_char(cfg.previous_month, 'YYYY-MM')
    GROUP BY target.seller_id
), grade_basis AS (
    SELECT seller.seller_id, month.month_key, month.start_utc,
           CASE WHEN month.month_start = cfg.target_month THEN coalesce(sales.amount, 0) ELSE 0 END AS amount
    FROM benchmark_seed_config AS cfg
    CROSS JOIN benchmark_seed_months AS month
    CROSS JOIN benchmark_seed_sellers AS seller
    LEFT JOIN previous_sales AS sales USING (seller_id)
    WHERE month.month_start = cfg.target_month OR NOT seller.newcomer
), grade_policy AS (
    SELECT basis.*, (
        SELECT id FROM public.seller_grade_policies AS policy
        WHERE policy.applied_from <= basis.start_utc
          AND (policy.applied_to IS NULL OR policy.applied_to > basis.start_utc)
          AND policy.min_sales_amount <= basis.amount
          AND (policy.max_sales_amount IS NULL OR policy.max_sales_amount >= basis.amount)
          AND policy.version = (
              SELECT max(candidate.version) FROM public.seller_grade_policies AS candidate
              WHERE candidate.applied_from <= basis.start_utc
                AND (candidate.applied_to IS NULL OR candidate.applied_to > basis.start_utc)
                AND candidate.min_sales_amount <= basis.amount
                AND (candidate.max_sales_amount IS NULL OR candidate.max_sales_amount >= basis.amount)
          )
    ) AS policy_id
    FROM grade_basis AS basis
)
INSERT INTO public.seller_grades (
    id, created_at, updated_at, seller_id, seller_grade_policy_id, calculated_month, grade_base_amount
)
SELECT md5('benchmark-grade:' || seller_id || ':' || month_key)::uuid,
       start_utc, start_utc, seller_id, policy_id, month_key, amount
FROM grade_policy;

ANALYZE benchmark_seed_target_rows;
ANALYZE public.settlement_seller_profiles;
ANALYZE public.seller_promotions;
ANALYZE public.seller_grades;

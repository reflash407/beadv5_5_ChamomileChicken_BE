-- 측정월 Job 1에 필요한 전월 확정 데이터를 같은 시드 트랜잭션에 적재한다.
CREATE TEMP TABLE benchmark_job1_previous_month ON COMMIT DROP AS
SELECT m.month_key, m.start_utc, m.end_utc
FROM benchmark_seed_months AS m
JOIN benchmark_seed_config AS cfg ON cfg.previous_month = m.month_start;

WITH totals AS (
    SELECT c.seller_id, c.settlement_month, m.end_utc, count(*) AS calculation_count,
           sum(c.settlement_base_amount) AS gross, sum(c.fee_amount) AS fee, sum(c.net_amount) AS net
    FROM benchmark_job1_previous_month AS m
    JOIN public.settlement_target_calculations AS c ON c.settlement_month = m.month_key
    GROUP BY c.seller_id, c.settlement_month, m.end_utc
)
UPDATE public.settlements AS s
SET original_amount = totals.gross,
    fee_amount = totals.fee,
    fee_rate = coalesce(trunc(totals.fee / nullif(totals.gross, 0), 4), 0),
    settlement_amount = totals.net,
    calculation_count = totals.calculation_count,
    status = 'CREATED'
FROM totals
WHERE s.seller_id = totals.seller_id AND s.settlement_month = totals.settlement_month;

UPDATE public.settlement_targets AS t
SET calculation_status = 'CALCULATED', calculation_completed_at = m.end_utc
FROM benchmark_job1_previous_month AS m
CROSS JOIN benchmark_seed_config AS cfg
WHERE t.settlement_month = m.month_key AND NOT cfg.prepare_calculations;

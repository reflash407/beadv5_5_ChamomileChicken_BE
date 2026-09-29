-- Job 1 시드는 전월만, Job 2 시드는 측정월까지 계산 결과를 적재한다.
CREATE TEMP TABLE benchmark_calculation_months ON COMMIT DROP AS
SELECT m.month_start, m.month_key, m.end_utc
FROM benchmark_seed_months AS m
CROSS JOIN benchmark_seed_config AS cfg
WHERE m.month_start = cfg.previous_month OR cfg.prepare_calculations;

-- Prepare one row per eligible seller and month before inserting the attached calculation details.
INSERT INTO public.settlements (
    id, created_at, updated_at, seller_id, settlement_month, original_amount,
    fee_amount, fee_rate, settlement_amount, calculation_count, status
)
SELECT md5('benchmark-settlement:' || seller.seller_id || ':' || m.month_key)::uuid,
       m.end_utc, m.end_utc, seller.seller_id, m.month_key, 0, 0, 0, 0, 0, 'PREPARING'
FROM benchmark_calculation_months AS m
CROSS JOIN benchmark_seed_config AS cfg
CROSS JOIN benchmark_seed_sellers AS seller
WHERE m.month_start = cfg.target_month OR NOT seller.newcomer;

INSERT INTO public.settlement_target_calculations (
    id, created_at, updated_at, settlement_target_id, settlement_month, seller_id,
    settlement_base_amount, seller_grade_id, grade_policy_id, base_fee_rate,
    applied_promotion_id, applied_promotion_type,
    promotion_discount_rate, applied_fee_rate, fee_amount, net_amount, calculated_at, settlement_id, aggregated_at
)
SELECT md5('benchmark-calculation:' || t.id)::uuid, m.end_utc, m.end_utc, t.id, t.settlement_month,
       t.seller_id, t.settlement_base_amount, g.id, p.id, p.fee_rate, promotion.id, promotion.promotion_type,
       p.fee_rate - rate.applied, rate.applied,
       fee.amount, t.settlement_base_amount - fee.amount, m.end_utc, s.id, m.end_utc
FROM benchmark_calculation_months AS m
JOIN benchmark_seed_target_rows AS t ON t.settlement_month = m.month_key AND t.target_type = 'PAYMENT'
JOIN public.settlements AS s ON s.settlement_month = m.month_key AND s.seller_id = t.seller_id
JOIN public.seller_grades AS g ON g.seller_id = t.seller_id AND g.calculated_month = m.month_key
JOIN public.seller_grade_policies AS p ON p.id = g.seller_grade_policy_id
JOIN public.settlement_seller_profiles AS profile ON profile.seller_id = t.seller_id
LEFT JOIN public.seller_promotions AS assignment ON assignment.seller_id = t.seller_id
    AND assignment.started_at <= t.occurred_at
    AND (assignment.ended_at IS NULL OR assignment.ended_at >= t.occurred_at)
    AND t.occurred_at < profile.registered_at + INTERVAL '30 days'
LEFT JOIN public.settlement_promotions AS promotion ON promotion.id = assignment.promotion_id
CROSS JOIN LATERAL (
    SELECT CASE promotion.application_type
        WHEN 'FIXED_RATE' THEN promotion.fee_rate
        WHEN 'RATE_DISCOUNT' THEN greatest(0, p.fee_rate - promotion.fee_rate)
        ELSE p.fee_rate
    END AS applied
) AS rate
CROSS JOIN LATERAL (SELECT trunc(t.settlement_base_amount * rate.applied, 2) AS amount) AS fee;

ANALYZE public.settlement_target_calculations;

INSERT INTO public.settlement_target_calculations (
    id, created_at, updated_at, settlement_target_id, settlement_month, seller_id,
    settlement_base_amount, seller_grade_id, grade_policy_id, base_fee_rate, promotion_discount_rate,
    applied_promotion_id, applied_promotion_type,
    applied_fee_rate, original_payment_target_calculation_id, fee_amount, net_amount, calculated_at, settlement_id, aggregated_at
)
SELECT md5('benchmark-calculation:' || t.id)::uuid, m.end_utc, m.end_utc, t.id, t.settlement_month,
       t.seller_id, t.settlement_base_amount, c.seller_grade_id, c.grade_policy_id, c.base_fee_rate,
       c.promotion_discount_rate, c.applied_promotion_id, c.applied_promotion_type, c.applied_fee_rate, c.id, fee.amount,
       t.settlement_base_amount - fee.amount, m.end_utc, s.id, m.end_utc
FROM benchmark_calculation_months AS m
JOIN benchmark_seed_target_rows AS t ON t.settlement_month = m.month_key AND t.target_type = 'REFUND'
JOIN public.settlements AS s ON s.settlement_month = m.month_key AND s.seller_id = t.seller_id
JOIN benchmark_seed_target_rows AS payment ON payment.payment_id = t.payment_id AND payment.target_type = 'PAYMENT'
JOIN public.settlement_target_calculations AS c ON c.settlement_target_id = payment.id
CROSS JOIN LATERAL (
    SELECT CASE WHEN -t.settlement_base_amount = c.settlement_base_amount THEN -c.fee_amount
                ELSE trunc(c.fee_amount * t.settlement_base_amount / c.settlement_base_amount, 2)
           END AS amount
) AS fee;

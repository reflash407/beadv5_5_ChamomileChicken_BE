WITH cutoff AS (
    SELECT (('1 month'::interval + :'month'::date) AT TIME ZONE 'Asia/Seoul') AT TIME ZONE 'UTC' AS end_utc
), eligible AS (
    SELECT settlement_month, target_type, count(*) AS count
    FROM public.settlement_targets CROSS JOIN cutoff
    WHERE calculation_status IN ('PENDING', 'ON_HOLD') AND occurred_at < cutoff.end_utc
    GROUP BY settlement_month, target_type
), results AS (
    SELECT t.settlement_month, t.target_type,
           count(DISTINCT t.id) AS targets,
           count(DISTINCT t.id) FILTER (WHERE t.calculation_status = 'PENDING') AS pending,
           count(DISTINCT t.id) FILTER (WHERE t.calculation_status = 'CALCULATED') AS calculated,
           count(DISTINCT t.id) FILTER (WHERE t.calculation_status = 'ON_HOLD') AS on_hold,
           count(DISTINCT t.id) FILTER (WHERE t.calculation_status = 'INVALID') AS invalid,
           count(c.id) AS results,
           count(*) FILTER (WHERE c.id IS NULL) AS missing,
           count(c.id) - count(DISTINCT t.id) FILTER (WHERE c.id IS NOT NULL) AS duplicates,
           count(DISTINCT t.id) FILTER (WHERE
               t.source_event_id IS NULL OR t.order_id IS NULL OR t.payment_id IS NULL
               OR t.product_id IS NULL OR t.seller_id IS NULL OR t.quantity <= 0
               OR t.settlement_month IS DISTINCT FROM
                   to_char(t.occurred_at AT TIME ZONE 'UTC' AT TIME ZONE 'Asia/Seoul', 'YYYY-MM')
               OR (t.target_type = 'PAYMENT' AND (
                   t.source_operation_id IS DISTINCT FROM ('SALE:' || t.order_id)
                   OR t.original_amount IS NULL OR t.seller_discount_amount IS NULL
                   OR t.platform_discount_amount IS NULL
                   OR t.original_amount - t.seller_discount_amount IS DISTINCT FROM t.settlement_base_amount
                   OR least(t.seller_discount_amount, t.platform_discount_amount,
                       t.settlement_base_amount - t.platform_discount_amount) < 0
                   OR profile.seller_id IS NULL OR t.occurred_at < profile.registered_at
                   OR grade.id IS NULL OR policy.id IS NULL
                   OR (t.occurred_at < profile.registered_at + INTERVAL '30 days' AND promotion.id IS NULL)
               ))
               OR (t.target_type = 'REFUND' AND (
                   t.refund_id IS NULL OR t.order_cancellation_id IS NULL
                   OR t.source_operation_id IS DISTINCT FROM ('REFUND:' || t.order_cancellation_id)
               ))
           ) AS invalid_sources,
           count(c.id) FILTER (WHERE
               c.settlement_month IS DISTINCT FROM t.settlement_month
               OR c.seller_id IS DISTINCT FROM t.seller_id
               OR c.settlement_base_amount IS DISTINCT FROM t.settlement_base_amount
               OR c.fee_amount IS NULL OR c.net_amount IS NULL
               OR c.net_amount IS DISTINCT FROM c.settlement_base_amount - c.fee_amount
               OR (t.target_type = 'PAYMENT' AND (
                   grade.id IS NULL OR policy.id IS NULL
                   OR c.seller_grade_id IS DISTINCT FROM grade.id
                   OR c.grade_policy_id IS DISTINCT FROM policy.id
                   OR c.base_fee_rate IS DISTINCT FROM policy.fee_rate
                   OR c.applied_promotion_id IS DISTINCT FROM promotion.id
                   OR c.applied_promotion_type IS DISTINCT FROM promotion.promotion_type
                   OR c.applied_fee_rate IS DISTINCT FROM expected.applied_rate
                   OR c.promotion_discount_rate IS DISTINCT FROM policy.fee_rate - expected.applied_rate
                   OR c.fee_amount IS DISTINCT FROM trunc(t.settlement_base_amount * expected.applied_rate, 2)
               ))
               OR (c.settlement_id IS NOT NULL AND (
                   s.id IS NULL OR s.seller_id IS DISTINCT FROM c.seller_id
                   OR s.settlement_month IS DISTINCT FROM c.settlement_month
               ))
               OR (t.target_type = 'REFUND' AND (
                   original.id IS NULL
                   OR original_target.target_type IS DISTINCT FROM 'PAYMENT'
                   OR original_target.payment_id IS DISTINCT FROM t.payment_id
                   OR original_target.order_id IS DISTINCT FROM t.order_id
                   OR original_target.product_id IS DISTINCT FROM t.product_id
                   OR original_target.occurred_at > t.occurred_at
                   OR original_target.quantity IS DISTINCT FROM t.quantity
                   OR original.seller_id IS DISTINCT FROM t.seller_id
                   OR original.seller_grade_id IS DISTINCT FROM c.seller_grade_id
                   OR original.grade_policy_id IS DISTINCT FROM c.grade_policy_id
                   OR original.applied_promotion_id IS DISTINCT FROM c.applied_promotion_id
                   OR original.applied_promotion_type IS DISTINCT FROM c.applied_promotion_type
                   OR original.base_fee_rate IS DISTINCT FROM c.base_fee_rate
                   OR original.promotion_discount_rate IS DISTINCT FROM c.promotion_discount_rate
                   OR original.applied_fee_rate IS DISTINCT FROM c.applied_fee_rate
                   OR c.fee_amount IS DISTINCT FROM CASE
                       WHEN -t.settlement_base_amount = original.settlement_base_amount THEN -original.fee_amount
                       ELSE trunc(original.fee_amount * t.settlement_base_amount
                           / nullif(original.settlement_base_amount, 0), 2)
                   END
               ))
           ) AS inconsistent,
           count(c.id) FILTER (WHERE c.settlement_id IS NOT NULL) AS aggregated
    FROM public.settlement_targets AS t
    LEFT JOIN public.settlement_target_calculations AS c ON c.settlement_target_id = t.id
    LEFT JOIN public.settlements AS s ON s.id = c.settlement_id
    LEFT JOIN public.settlement_target_calculations AS original ON original.id = c.original_payment_target_calculation_id
    LEFT JOIN public.settlement_targets AS original_target ON original_target.id = original.settlement_target_id
    LEFT JOIN public.settlement_seller_profiles AS profile ON t.target_type = 'PAYMENT' AND profile.seller_id = t.seller_id
    LEFT JOIN public.seller_grades AS grade ON t.target_type = 'PAYMENT'
        AND grade.seller_id = t.seller_id AND grade.calculated_month = t.settlement_month
    LEFT JOIN public.seller_grade_policies AS policy ON policy.id = grade.seller_grade_policy_id
    LEFT JOIN public.seller_promotions AS assignment ON profile.seller_id IS NOT NULL
        AND assignment.seller_id = t.seller_id AND assignment.started_at <= t.occurred_at
        AND (assignment.ended_at IS NULL OR assignment.ended_at >= t.occurred_at)
        AND t.occurred_at < profile.registered_at + INTERVAL '30 days'
    LEFT JOIN public.settlement_promotions AS promotion ON promotion.id = assignment.promotion_id
    CROSS JOIN LATERAL (
        SELECT CASE promotion.application_type
            WHEN 'FIXED_RATE' THEN promotion.fee_rate
            WHEN 'RATE_DISCOUNT' THEN greatest(0, policy.fee_rate - promotion.fee_rate)
            ELSE policy.fee_rate
        END AS applied_rate
    ) AS expected
    GROUP BY t.settlement_month, t.target_type
)
SELECT json_build_object(
    'eligible', (SELECT coalesce(json_agg(e ORDER BY e.settlement_month, e.target_type), '[]'::json) FROM eligible AS e),
    'results', (SELECT json_agg(r ORDER BY r.settlement_month, r.target_type) FROM results AS r)
);

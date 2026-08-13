BEGIN READ ONLY;
SET LOCAL max_parallel_workers_per_gather = 0;

WITH payment_profile AS (
    SELECT t.id, t.seller_id, (t.occurred_at AT TIME ZONE 'UTC' AT TIME ZONE 'Asia/Seoul')::date AS day,
           t.occurred_at < profile.registered_at AS before_approval,
           g.id IS NULL OR policy.id IS NULL AS missing_grade,
           t.occurred_at < profile.registered_at + INTERVAL '30 days'
               AND promotion.id IS NULL AS missing_effective_promotion,
           CASE WHEN promotion.id IS NULL THEN 'NONE' ELSE promotion.application_type END AS promotion_type
    FROM public.settlement_targets AS t
    LEFT JOIN public.settlement_seller_profiles AS profile ON profile.seller_id = t.seller_id
    LEFT JOIN public.seller_grades AS g ON g.seller_id = t.seller_id AND g.calculated_month = t.settlement_month
    LEFT JOIN public.seller_grade_policies AS policy ON policy.id = g.seller_grade_policy_id
    LEFT JOIN public.seller_promotions AS assignment ON assignment.seller_id = t.seller_id
        AND t.occurred_at >= assignment.started_at
        AND (assignment.ended_at IS NULL OR t.occurred_at <= assignment.ended_at)
        AND t.occurred_at < profile.registered_at + INTERVAL '30 days'
    LEFT JOIN public.settlement_promotions AS promotion ON promotion.id = assignment.promotion_id
    WHERE t.target_type = 'PAYMENT' AND t.settlement_month = to_char(:'month'::date, 'YYYY-MM')
), refund_profile AS (
    SELECT (refund.occurred_at AT TIME ZONE 'UTC' AT TIME ZONE 'Asia/Seoul')::date AS day,
           payment.settlement_month < refund.settlement_month AS cross_month,
           refund.settlement_base_amount, payment.settlement_base_amount AS original_amount,
           original.applied_promotion_id IS NOT NULL AS original_promoted,
           payment.id IS NULL OR refund.occurred_at <= payment.occurred_at
               OR refund.order_id IS DISTINCT FROM payment.order_id
               OR refund.seller_id IS DISTINCT FROM payment.seller_id
               OR refund.product_id IS DISTINCT FROM payment.product_id
               OR refund.quantity IS DISTINCT FROM payment.quantity
               OR refund.quantity <= 0
               OR (payment.settlement_month < refund.settlement_month AND original.id IS NULL)
               OR refund.settlement_base_amount > 0
               OR -refund.settlement_base_amount > payment.settlement_base_amount AS invalid
    FROM public.settlement_targets AS refund
    LEFT JOIN public.settlement_targets AS payment ON payment.target_type = 'PAYMENT'
        AND payment.payment_id = refund.payment_id
    LEFT JOIN public.settlement_target_calculations AS original ON original.settlement_target_id = payment.id
    WHERE refund.target_type = 'REFUND' AND refund.settlement_month = to_char(:'month'::date, 'YYYY-MM')
), refunds_by_day AS (
    SELECT day, count(*) AS count FROM refund_profile GROUP BY day
), grades AS (
    SELECT policy.grade_code, count(*) AS count
    FROM public.seller_grades AS grade
    JOIN public.seller_grade_policies AS policy ON policy.id = grade.seller_grade_policy_id
    WHERE grade.calculated_month = to_char(:'month'::date, 'YYYY-MM')
    GROUP BY policy.grade_code
), payments_by_promotion AS (
    SELECT promotion_type, count(*) AS count FROM payment_profile GROUP BY promotion_type
), payments_by_day AS (
    SELECT day, count(*) AS count FROM payment_profile GROUP BY day
), payments_by_seller AS (
    SELECT seller_id, count(*) AS count FROM payment_profile GROUP BY seller_id
)
SELECT json_build_object(
    'seller_count', (SELECT count(*) FROM public.settlement_seller_profiles),
    'grade_count', (SELECT coalesce(sum(count), 0) FROM grades),
    'grade_basis_mismatches', (
        SELECT count(*) FROM public.seller_grades AS grade
        LEFT JOIN public.settlements AS previous ON previous.seller_id = grade.seller_id
            AND previous.settlement_month = to_char(:'month'::date - INTERVAL '1 month', 'YYYY-MM')
        WHERE grade.calculated_month = to_char(:'month'::date, 'YYYY-MM')
            AND grade.grade_base_amount IS DISTINCT FROM greatest(coalesce(previous.original_amount, 0), 0)
    ),
    'grades', (SELECT coalesce(json_object_agg(grade_code, count), '{}'::json) FROM grades),
    'promotion_assignment_count', (SELECT count(*) FROM public.seller_promotions),
    'promotion_start_dates', (SELECT count(DISTINCT (started_at AT TIME ZONE 'UTC' AT TIME ZONE 'Asia/Seoul')::date)
                              FROM public.seller_promotions),
    'payment_count', (SELECT count(*) FROM payment_profile),
    'sellers_with_payments', (SELECT count(*) FROM payments_by_seller),
    'payments_per_seller', (SELECT json_build_object(
        'median', percentile_disc(0.5) WITHIN GROUP (ORDER BY count),
        'p95', percentile_disc(0.95) WITHIN GROUP (ORDER BY count), 'max', max(count)) FROM payments_by_seller),
    'payments_without_grade', (SELECT count(*) FROM payment_profile WHERE missing_grade),
    'payments_before_approval', (SELECT count(*) FROM payment_profile WHERE before_approval IS DISTINCT FROM false),
    'payments_missing_effective_promotion', (SELECT count(*) FROM payment_profile WHERE missing_effective_promotion),
    'payments_by_promotion', (SELECT coalesce(json_object_agg(promotion_type, count), '{}'::json) FROM payments_by_promotion),
    'payments_by_day', (SELECT coalesce(json_object_agg(day, count ORDER BY day), '{}'::json) FROM payments_by_day),
    'refund_count', (SELECT count(*) FROM refund_profile),
    'cross_month_refunds', (SELECT count(*) FROM refund_profile WHERE cross_month),
    'cross_month_refunds_with_original_promotion', (SELECT count(*) FROM refund_profile WHERE cross_month AND original_promoted),
    'duplicate_refund_ids', (SELECT count(refund_id) - count(DISTINCT refund_id)
                             FROM public.settlement_targets WHERE target_type = 'REFUND'),
    'duplicate_cancellation_ids', (SELECT count(order_cancellation_id) - count(DISTINCT order_cancellation_id)
                                   FROM public.settlement_targets WHERE target_type = 'REFUND'),
    'zero_refunds', (SELECT count(*) FROM refund_profile WHERE settlement_base_amount = 0),
    'full_refunds', (SELECT count(*) FROM refund_profile WHERE settlement_base_amount < 0
                        AND -settlement_base_amount = original_amount),
    'partial_refunds', (SELECT count(*) FROM refund_profile WHERE settlement_base_amount < 0
                           AND -settlement_base_amount < original_amount),
    'invalid_refunds', (SELECT count(*) FROM refund_profile WHERE invalid),
    'refunds_by_day', (SELECT coalesce(json_object_agg(day, count ORDER BY day), '{}'::json) FROM refunds_by_day)
);

COMMIT;

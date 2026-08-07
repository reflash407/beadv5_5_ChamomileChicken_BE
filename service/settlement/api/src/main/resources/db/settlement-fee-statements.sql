-- Apply before starting the new Job 2 workers. Keep aggregation and adjustments paused during backfill.
BEGIN;

CREATE TABLE IF NOT EXISTS public.settlement_fee_statements (
    settlement_id uuid NOT NULL REFERENCES public.settlements(id) ON DELETE CASCADE,
    rate_micros bigint NOT NULL,
    base_amount numeric(19, 2) NOT NULL,
    fee_amount numeric(19, 2) NOT NULL,
    transaction_count bigint NOT NULL,
    PRIMARY KEY (settlement_id, rate_micros)
);

INSERT INTO public.settlement_fee_statements
    (settlement_id, rate_micros, base_amount, fee_amount, transaction_count)
SELECT c.settlement_id, coalesce((c.applied_fee_rate * 1000000)::bigint, -1),
       sum(c.settlement_base_amount), sum(c.fee_amount), count(*)
FROM public.settlement_target_calculations c
JOIN public.settlements s ON s.id = c.settlement_id
WHERE s.status <> 'PREPARING'
GROUP BY c.settlement_id, c.applied_fee_rate
ON CONFLICT (settlement_id, rate_micros) DO NOTHING;

COMMIT;

BEGIN;

INSERT INTO public.settlements (
    id, seller_id, settlement_month, original_amount, fee_amount, fee_rate,
    settlement_amount, calculation_count, status, created_at, updated_at
)
SELECT md5('job3-settlement-' || n)::uuid,
       md5('job3-seller-' || n)::uuid,
       :'month', gross, gross / 10.0, 0.10, gross * 0.90,
       1 + n % 40, 'CREATED', :'created_at'::timestamp, :'created_at'::timestamp
FROM generate_series(1, :sellers) AS seller(n)
CROSS JOIN LATERAL (SELECT 10000 + (n::bigint * 7919) % 490000 AS gross) AS amount;

INSERT INTO public.settlement_payout_destinations (seller_id, destination, enabled)
SELECT seller_id, 'bench-' || seller_id, true
FROM public.settlements WHERE settlement_month = :'month';

COMMIT;
ANALYZE;

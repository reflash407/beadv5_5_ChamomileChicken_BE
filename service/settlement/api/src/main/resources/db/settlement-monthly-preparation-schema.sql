BEGIN;

ALTER TABLE public.settlements DROP CONSTRAINT IF EXISTS settlements_status_check;
ALTER TABLE public.settlements ADD CONSTRAINT settlements_status_check
    CHECK (status IN ('PREPARING', 'CREATED', 'PENDING', 'UNKNOWN', 'NEEDS_REVIEW', 'COMPLETED', 'FAILED'));

CREATE INDEX IF NOT EXISTS idx_stc_settlement_id
    ON public.settlement_target_calculations (settlement_id);

COMMIT;

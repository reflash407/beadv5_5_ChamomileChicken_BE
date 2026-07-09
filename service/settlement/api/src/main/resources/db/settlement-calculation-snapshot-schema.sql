BEGIN;

-- Add the column before setting the volatile default so historical rows stay untouched.
ALTER TABLE public.settlement_target_calculations ADD COLUMN IF NOT EXISTS inserted_xid bigint;
ALTER TABLE public.settlement_target_calculations ALTER COLUMN inserted_xid SET DEFAULT txid_current();

COMMIT;

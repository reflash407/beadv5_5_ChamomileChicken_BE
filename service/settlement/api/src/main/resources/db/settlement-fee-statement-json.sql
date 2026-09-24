ALTER TABLE public.settlements ADD COLUMN IF NOT EXISTS fee_statement_lines jsonb;

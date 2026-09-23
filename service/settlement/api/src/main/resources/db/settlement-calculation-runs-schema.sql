BEGIN;

ALTER TABLE public.settlement_target_calculations ADD COLUMN IF NOT EXISTS calculation_run_id uuid;
ALTER TABLE public.settlement_targets ADD COLUMN IF NOT EXISTS calculation_exception_run_id uuid;

CREATE TABLE IF NOT EXISTS public.settlement_calculation_runs (
    id uuid PRIMARY KEY,
    kind varchar(16) NOT NULL,
    settlement_month varchar(7) NOT NULL,
    business_date date NOT NULL,
    input_from_at timestamptz NOT NULL,
    input_cutoff_at timestamptz NOT NULL,
    previous_business_date date,
    source_run_id uuid,
    reason varchar(500),
    completed boolean NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_calculation_runs_window
    ON public.settlement_calculation_runs (kind, completed, input_cutoff_at);
CREATE INDEX IF NOT EXISTS idx_calculation_runs_month
    ON public.settlement_calculation_runs (settlement_month, completed);
CREATE INDEX IF NOT EXISTS idx_stc_calculation_run
    ON public.settlement_target_calculations (calculation_run_id) WHERE calculation_run_id IS NOT NULL;
CREATE INDEX IF NOT EXISTS idx_settlement_targets_exception_run
    ON public.settlement_targets (calculation_exception_run_id) WHERE calculation_exception_run_id IS NOT NULL;
CREATE INDEX IF NOT EXISTS idx_settlement_targets_created_cursor
    ON public.settlement_targets (settlement_month, target_type, created_at, id)
    WHERE calculation_status <> 'INVALID';
CREATE INDEX IF NOT EXISTS idx_settlement_targets_held_cursor
    ON public.settlement_targets (settlement_month, target_type, created_at, id)
    WHERE calculation_status = 'ON_HOLD';

CREATE TABLE IF NOT EXISTS public.settlement_adjustment_history (
    id uuid PRIMARY KEY,
    settlement_id uuid NOT NULL,
    run_id uuid NOT NULL,
    new_settlement boolean NOT NULL,
    previous_amount numeric(19, 2) NOT NULL,
    adjusted_amount numeric(19, 2) NOT NULL,
    gross_delta numeric(19, 2) NOT NULL,
    fee_delta numeric(19, 2) NOT NULL,
    calculation_count_delta bigint NOT NULL,
    created_at timestamp NOT NULL,
    updated_at timestamp NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_settlement_adjustment_history_settlement
    ON public.settlement_adjustment_history (settlement_id, created_at);

COMMIT;

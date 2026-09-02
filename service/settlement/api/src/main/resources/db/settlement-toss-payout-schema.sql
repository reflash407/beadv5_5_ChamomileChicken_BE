BEGIN;

ALTER TABLE public.settlements DROP CONSTRAINT IF EXISTS settlements_status_check;
ALTER TABLE public.settlements ADD CONSTRAINT settlements_status_check
    CHECK (status IN ('PREPARING', 'CREATED', 'PENDING', 'UNKNOWN', 'NEEDS_REVIEW', 'COMPLETED', 'FAILED'));

CREATE TABLE IF NOT EXISTS public.settlement_payout_destinations (
    seller_id uuid PRIMARY KEY,
    destination varchar(255) NOT NULL UNIQUE,
    enabled boolean NOT NULL
);

CREATE TABLE IF NOT EXISTS public.payout_batches (
    id uuid PRIMARY KEY,
    idempotency_key varchar(255) NOT NULL UNIQUE,
    request_payload text NOT NULL,
    settlement_month varchar(7) NOT NULL,
    expected_payout_date date NOT NULL,
    provider_scope varchar(255) NOT NULL,
    status varchar(24) NOT NULL,
    attempt_count integer NOT NULL,
    first_send_started_at timestamptz,
    last_send_started_at timestamptz,
    next_retry_at timestamptz,
    lease_token uuid,
    lease_until timestamptz,
    last_error_code varchar(255)
);

CREATE TABLE IF NOT EXISTS public.payout_items (
    id uuid PRIMARY KEY,
    batch_id uuid NOT NULL REFERENCES public.payout_batches(id),
    settlement_id uuid NOT NULL REFERENCES public.settlements(id),
    active_settlement_id uuid UNIQUE,
    attempt_no integer NOT NULL,
    retry_of_item_id uuid REFERENCES public.payout_items(id),
    ref_payout_id varchar(50) NOT NULL UNIQUE,
    toss_payout_id varchar(35) UNIQUE,
    destination varchar(255) NOT NULL,
    amount numeric(19, 2) NOT NULL,
    currency varchar(3) NOT NULL,
    expected_payout_date date NOT NULL,
    provider_payout_date date,
    status varchar(24) NOT NULL,
    provider_status varchar(40),
    next_check_at timestamptz,
    finalized_at timestamptz,
    last_error_code varchar(255),
    retry_approved boolean NOT NULL,
    CONSTRAINT uk_payout_item_attempt UNIQUE (settlement_id, attempt_no),
    CHECK (amount > 0),
    CHECK (
        (status IN ('AWAITING_ACCEPTANCE', 'ACCEPTED', 'PROCESSING', 'SUCCEEDED')
            AND active_settlement_id IS NOT NULL AND active_settlement_id = settlement_id)
        OR (status IN ('NOT_ACCEPTED', 'FAILED', 'CANCELED') AND active_settlement_id IS NULL)
    )
);

CREATE TABLE IF NOT EXISTS public.settlement_offsets (
    id uuid PRIMARY KEY,
    debt_settlement_id uuid NOT NULL REFERENCES public.settlements(id),
    credit_settlement_id uuid NOT NULL REFERENCES public.settlements(id),
    amount numeric(19, 2) NOT NULL CHECK (amount > 0),
    applied_at timestamptz NOT NULL,
    CONSTRAINT uk_settlement_offset_pair UNIQUE (debt_settlement_id, credit_settlement_id),
    CHECK (debt_settlement_id <> credit_settlement_id)
);

CREATE TABLE IF NOT EXISTS public.settlement_offset_results (
    settlement_id uuid PRIMARY KEY REFERENCES public.settlements(id),
    payout_amount numeric(19, 2) NOT NULL CHECK (payout_amount >= 0)
);

CREATE TABLE IF NOT EXISTS public.payout_webhook_inbox (
    event_id varchar(64) PRIMARY KEY,
    payload text NOT NULL,
    received_at timestamptz NOT NULL,
    processed_at timestamptz,
    next_retry_at timestamptz,
    attempt_count integer NOT NULL,
    last_error_code varchar(255)
);

CREATE TABLE IF NOT EXISTS public.payout_reconciliation_findings (
    id varchar(64) PRIMARY KEY,
    kind varchar(255) NOT NULL,
    ref_payout_id varchar(255),
    toss_payout_id varchar(255),
    payout_date_from date,
    payout_date_to date,
    detected_at timestamptz NOT NULL,
    resolved_at timestamptz
);

CREATE INDEX IF NOT EXISTS idx_payout_batches_retry ON public.payout_batches(status, next_retry_at);
CREATE INDEX IF NOT EXISTS idx_payout_batches_lease ON public.payout_batches(status, lease_until);
CREATE INDEX IF NOT EXISTS idx_payout_items_batch ON public.payout_items(batch_id);
CREATE INDEX IF NOT EXISTS idx_payout_items_check ON public.payout_items(status, next_check_at);
CREATE INDEX IF NOT EXISTS idx_payout_items_date ON public.payout_items(expected_payout_date);
CREATE INDEX IF NOT EXISTS idx_payout_items_provider_date ON public.payout_items(provider_payout_date);
CREATE INDEX IF NOT EXISTS idx_payout_inbox_pending ON public.payout_webhook_inbox(processed_at, next_retry_at);
CREATE INDEX IF NOT EXISTS idx_settlement_offsets_credit ON public.settlement_offsets(credit_settlement_id);
CREATE INDEX IF NOT EXISTS idx_settlements_open_debt ON public.settlements(settlement_month, seller_id)
    WHERE status = 'CREATED' AND settlement_amount < 0;

COMMIT;

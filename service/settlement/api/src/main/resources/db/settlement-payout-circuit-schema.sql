CREATE TABLE IF NOT EXISTS public.payout_submission_pauses (
    provider_scope varchar(255) PRIMARY KEY,
    resume_at timestamptz,
    probe_token uuid,
    probe_until timestamptz
);

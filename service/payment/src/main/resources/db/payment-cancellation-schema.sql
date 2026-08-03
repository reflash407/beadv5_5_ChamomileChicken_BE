BEGIN;

DO $$
BEGIN
    IF to_regclass('public.refunds') IS NOT NULL THEN
        ALTER TABLE public.refunds RENAME TO payment_cancellations;
    END IF;

    IF EXISTS (
        SELECT FROM information_schema.columns
        WHERE table_schema = 'public' AND table_name = 'payment_cancellations'
            AND column_name = 'order_cancellation_id'
    ) THEN
        ALTER TABLE public.payment_cancellations RENAME COLUMN order_cancellation_id TO order_refund_id;
    END IF;

    IF EXISTS (
        SELECT FROM information_schema.columns
        WHERE table_schema = 'public' AND table_name = 'payment_cancellations'
            AND column_name = 'refund_status'
    ) THEN
        ALTER TABLE public.payment_cancellations RENAME COLUMN refund_status TO cancellation_status;
    END IF;
END
$$;

ALTER TABLE public.payment_cancellations ADD COLUMN IF NOT EXISTS send_until TIMESTAMPTZ;

-- 기존 UTC·서울 로컬 시각에는 더 이른 쪽인 서울 시각을 적용한다.
UPDATE public.payment_cancellations
SET send_until = (requested_at AT TIME ZONE 'Asia/Seoul') + INTERVAL '336 hours'
WHERE send_until IS NULL;

ALTER TABLE public.payment_cancellations ALTER COLUMN send_until SET NOT NULL;

COMMIT;

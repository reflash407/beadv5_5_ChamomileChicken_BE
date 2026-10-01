BEGIN;

DO $$
BEGIN
    IF to_regclass('public.order_cancellations') IS NOT NULL THEN
        ALTER TABLE public.order_cancellations RENAME TO order_refunds;
    END IF;
END
$$;

COMMIT;

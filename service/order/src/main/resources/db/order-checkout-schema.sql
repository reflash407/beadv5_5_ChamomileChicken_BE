BEGIN;

ALTER TABLE orders ADD COLUMN IF NOT EXISTS expected_pg_amount NUMERIC(19, 2);

UPDATE orders SET status = 'PAID' WHERE status = 'REFUNDED';

ALTER TABLE orders
    DROP COLUMN IF EXISTS checkout_phase,
    DROP COLUMN IF EXISTS stock_reservation_id,
    DROP COLUMN IF EXISTS deposit_hold_id;

COMMIT;

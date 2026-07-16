BEGIN;

ALTER TABLE public.products_users ADD COLUMN IF NOT EXISTS order_id UUID;
CREATE UNIQUE INDEX IF NOT EXISTS ux_products_users_order_id ON public.products_users (order_id);

DO $$
BEGIN
	IF to_regclass('public.stock_reservations') IS NULL THEN
		RETURN;
	END IF;

	UPDATE public.products_users attendee
	SET order_id = reservation.id,
		status = reservation.status
	FROM public.stock_reservations reservation
	WHERE attendee.id = reservation.product_user_id
		AND attendee.order_id IS NULL;

	INSERT INTO public.products_users (
		id, order_id, product_schedule_id, user_id, guest_count,
		status, restore_status, reg_dt, modify_dt
	)
	SELECT COALESCE(reservation.product_user_id, reservation.id), reservation.id,
		reservation.schedule_id, reservation.user_id, reservation.quantity,
		reservation.status, 0, reservation.created_at, reservation.updated_at
	FROM public.stock_reservations reservation
	WHERE NOT EXISTS (
		SELECT 1
		FROM public.products_users attendee
		WHERE attendee.order_id = reservation.id
	);
END
$$;

COMMIT;

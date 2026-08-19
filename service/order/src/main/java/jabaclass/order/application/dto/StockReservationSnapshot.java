package jabaclass.order.application.dto;

import java.util.UUID;

public record StockReservationSnapshot(
	UUID reservationId,
	String status,
	UUID productUserId,
	UUID scheduleId,
	int quantity
) {
}

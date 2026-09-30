package jabaclass.order.infrastructure.client.product.dto;

import java.time.Instant;
import java.util.UUID;

public record StockReservationRequestDto(
	UUID orderId,
	UUID userId,
	UUID scheduleId,
	int quantity,
	Instant paymentDeadline,
	UUID productId
) {
}

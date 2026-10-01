package jabaclass.product.presentation.dto.request;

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

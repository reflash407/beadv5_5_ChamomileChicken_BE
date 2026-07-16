package jabaclass.product.infrastructure.kafka.order;

import java.time.Instant;
import java.util.UUID;

import jabaclass.product.presentation.dto.request.StockReservationRequestDto;

public record StockReservationEvent(
	UUID eventId,
	UUID orderId,
	UUID userId,
	UUID scheduleId,
	int quantity,
	Instant paymentDeadline,
	UUID cancellationId) {
	public StockReservationRequestDto toRequest() {
		return new StockReservationRequestDto(
			orderId,
			userId,
			scheduleId,
			quantity,
			paymentDeadline,
			null
		);
	}
}

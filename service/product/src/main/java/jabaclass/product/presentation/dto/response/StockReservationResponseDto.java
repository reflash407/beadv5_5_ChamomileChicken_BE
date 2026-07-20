package jabaclass.product.presentation.dto.response;

import java.util.UUID;

import jabaclass.product.domain.model.ProductUser;

public record StockReservationResponseDto(
	UUID reservationId,
	String status,
	UUID productUserId,
	UUID scheduleId,
	int quantity
) {
	public static StockReservationResponseDto from(ProductUser reservation) {
		return new StockReservationResponseDto(
			reservation.getOrderId(),
			reservation.getStatus().name(),
			reservation.getId(),
			reservation.getProductScheduleId(),
			reservation.getGuestCount()
		);
	}
}

package jabaclass.order.infrastructure.kafka.product.dto;

import java.time.Instant;
import java.util.UUID;

/** 주문 결과에 따른 재고 확정·해제·반환 요청. 예약 원거래는 orderId로 식별한다. */
public record StockReservationEvent(
	UUID eventId,
	UUID orderId,
	UUID userId,
	UUID scheduleId,
	int quantity,
	Instant paymentDeadline,
	UUID cancellationId) {
}

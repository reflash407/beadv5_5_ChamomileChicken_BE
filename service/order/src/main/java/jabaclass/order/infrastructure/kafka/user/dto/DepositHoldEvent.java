package jabaclass.order.infrastructure.kafka.user.dto;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/** amount는 사용 확정·해제 시 원보류액, 환불 시 주문이 계산한 포인트 반환액이다. */
public record DepositHoldEvent(
	UUID eventId,
	UUID orderId,
	UUID userId,
	BigDecimal amount,
	Instant paymentDeadline,
	UUID cancellationId) {
}

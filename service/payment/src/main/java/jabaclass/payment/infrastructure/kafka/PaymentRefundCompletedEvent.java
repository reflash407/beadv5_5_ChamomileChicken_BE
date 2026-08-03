package jabaclass.payment.infrastructure.kafka;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.UUID;

/** PG 취소 결과만 전달한다. 포인트 반환·재고 복구·정산 계산은 주문이 조율한다. */
public record PaymentRefundCompletedEvent(
	UUID eventId,
	UUID orderId,
	UUID paymentId,
	UUID refundId,
	UUID cancellationId,
	BigDecimal pgRefundAmount,
	LocalDateTime occurredAt) {
}

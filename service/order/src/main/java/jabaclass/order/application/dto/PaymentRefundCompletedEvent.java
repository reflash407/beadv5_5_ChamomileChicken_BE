package jabaclass.order.application.dto;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.UUID;

/** Payment가 확정한 PG 취소 결과. 포인트/재고/정산 금액은 포함하지 않는다. */
public record PaymentRefundCompletedEvent(
	UUID eventId,
	UUID orderId,
	UUID paymentId,
	UUID refundId,
	UUID cancellationId,
	BigDecimal pgRefundAmount,
	LocalDateTime occurredAt) {
}

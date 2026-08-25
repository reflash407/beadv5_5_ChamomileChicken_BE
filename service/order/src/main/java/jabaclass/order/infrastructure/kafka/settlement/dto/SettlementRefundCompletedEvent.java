package jabaclass.order.infrastructure.kafka.settlement.dto;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.UUID;

public record SettlementRefundCompletedEvent(
	UUID eventId,
	UUID orderId,
	UUID paymentId,
	UUID refundId,
	UUID sellerId,
	UUID productId,
	BigDecimal settlementBaseAmount,
	LocalDateTime occurredAt,
	UUID orderCancellationId,
	String sourceOperationId,
	int quantity) {
	public SettlementRefundCompletedEvent(
		UUID eventId,
		UUID orderId,
		UUID paymentId,
		UUID refundId,
		UUID sellerId,
		UUID productId,
		BigDecimal settlementBaseAmount,
		LocalDateTime occurredAt
	) {
		this(
			eventId,
			orderId,
			paymentId,
			refundId,
			sellerId,
			productId,
			settlementBaseAmount,
			occurredAt,
			refundId,
			"REFUND:" + refundId,
			1
		);
	}
}

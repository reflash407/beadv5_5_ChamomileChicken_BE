package jabaclass.order.infrastructure.kafka.settlement.dto;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.UUID;

public record SettlementPaymentCompletedEvent(
	UUID eventId,
	UUID orderId,
	UUID paymentId,
	UUID sellerId,
	UUID productId,
	BigDecimal settlementBaseAmount,
	LocalDateTime occurredAt,
	String sourceOperationId,
	BigDecimal originalAmount,
	BigDecimal sellerDiscountAmount,
	BigDecimal platformDiscountAmount,
	int quantity) {
	public SettlementPaymentCompletedEvent(
		UUID eventId,
		UUID orderId,
		UUID paymentId,
		UUID sellerId,
		UUID productId,
		BigDecimal settlementBaseAmount,
		LocalDateTime occurredAt
	) {
		this(
			eventId,
			orderId,
			paymentId,
			sellerId,
			productId,
			settlementBaseAmount,
			occurredAt,
			"SALE:" + orderId,
			settlementBaseAmount,
			BigDecimal.ZERO,
			BigDecimal.ZERO,
			1
		);
	}
}

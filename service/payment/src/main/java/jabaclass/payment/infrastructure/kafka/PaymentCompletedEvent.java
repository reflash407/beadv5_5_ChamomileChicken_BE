package jabaclass.payment.infrastructure.kafka;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.UUID;

public record PaymentCompletedEvent(
	UUID eventId, UUID paymentId, UUID orderId, LocalDateTime occurredAt, BigDecimal pgAmount) {
	public PaymentCompletedEvent(
		UUID eventId,
		UUID paymentId,
		UUID orderId,
		LocalDateTime at
	) {
		this(
			eventId,
			paymentId,
			orderId,
			at,
			null
		);
	}
}

package jabaclass.order.infrastructure.client.payment.dto;

import java.math.BigDecimal;
import java.util.UUID;

public record PaymentPrepareRequestDto(
	UUID orderId,
	BigDecimal pgAmount,
	String paymentMethod,
	java.time.Instant paymentDeadline) {
	public PaymentPrepareRequestDto(UUID id, BigDecimal amount, String method) {
		this(
			id,
			amount,
			method,
			null
		);
	}
}

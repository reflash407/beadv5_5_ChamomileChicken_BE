package jabaclass.payment.presentation.dto.request;

import java.math.BigDecimal;
import java.util.UUID;

import jabaclass.payment.domain.model.PaymentMethod;

public record PreparePaymentRequestDto(
	UUID orderId,
	BigDecimal pgAmount,
	PaymentMethod paymentMethod,
	java.time.Instant paymentDeadline) {
	public PreparePaymentRequestDto(UUID orderId, BigDecimal pgAmount, PaymentMethod method) {
		this(
			orderId,
			pgAmount,
			method,
			null
		);
	}
}

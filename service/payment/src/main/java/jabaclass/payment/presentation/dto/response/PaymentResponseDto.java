package jabaclass.payment.presentation.dto.response;

import java.math.BigDecimal;
import java.util.UUID;

import jabaclass.payment.domain.model.Payment;
import jabaclass.payment.domain.model.PaymentStatus;

public record PaymentResponseDto(
	UUID paymentId,
	UUID orderId,
	BigDecimal pgAmount,
	PaymentStatus status,
	java.time.LocalDateTime paidAt) {
	public PaymentResponseDto(
		UUID id,
		UUID orderId,
		BigDecimal amount,
		PaymentStatus status
	) {
		this(
			id,
			orderId,
			amount,
			status,
			null
		);
	}

	public static PaymentResponseDto from(Payment payment) {
		return new PaymentResponseDto(
			payment.getId(),
			payment.getOrderId(),
			payment.getPgAmount(),
			payment.getStatus(),
			payment.getPaidAt()
		);
	}
}

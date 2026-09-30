package jabaclass.order.application.dto;

import java.math.BigDecimal;
import java.util.UUID;

public record PaymentPrepareResponseDto(
	UUID paymentId,
	UUID orderId,
	BigDecimal pgAmount,
	String status,
	java.time.LocalDateTime paidAt) {
	public PaymentPrepareResponseDto(
		UUID id,
		UUID orderId,
		BigDecimal amount,
		String status
	) {
		this(
			id,
			orderId,
			amount,
			status,
			null
		);
	}
}

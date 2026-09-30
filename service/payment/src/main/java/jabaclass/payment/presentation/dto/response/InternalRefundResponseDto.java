package jabaclass.payment.presentation.dto.response;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.UUID;

public record InternalRefundResponseDto(
	UUID refundId,
	UUID paymentId,
	BigDecimal pgRefundAmount,
	LocalDateTime processedAt,
	String status) {
	public InternalRefundResponseDto(
		UUID id,
		UUID paymentId,
		BigDecimal amount,
		LocalDateTime at
	) {
		this(
			id,
			paymentId,
			amount,
			at,
			"COMPLETED"
		);
	}
}

package jabaclass.order.application.port.external;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

import jabaclass.order.application.dto.InternalRefundResponseDto;
import jabaclass.order.application.dto.PaymentPrepareResponseDto;

public interface PaymentPort {
	PaymentPrepareResponseDto prepare(
		UUID orderId,
		BigDecimal pgAmount,
		String paymentMethod,
		Instant paymentDeadline
	);

	InternalRefundResponseDto cancel(
		UUID orderId,
		UUID paymentId,
		BigDecimal amount,
		UUID cancellationId
	);

	PaymentPrepareResponseDto get(UUID orderId);

	PaymentPrepareResponseDto expire(UUID orderId, BigDecimal amount, Instant deadline);
}

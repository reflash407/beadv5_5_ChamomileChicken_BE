package jabaclass.order.infrastructure.client.payment.dto;

import java.math.BigDecimal;
import java.util.UUID;

public record InternalRefundRequestDto(
	UUID orderId, UUID paymentId, BigDecimal pgRefundAmount, UUID orderCancellationId) {
}

package jabaclass.order.infrastructure.client.user.dto;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

public record DepositHoldRequestDto(
	UUID orderId, UUID userId, BigDecimal amount, Instant paymentDeadline, UUID cancellationId
) {
}

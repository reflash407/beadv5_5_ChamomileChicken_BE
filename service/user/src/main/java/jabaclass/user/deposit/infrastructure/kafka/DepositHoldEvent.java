package jabaclass.user.deposit.infrastructure.kafka;

import jabaclass.user.deposit.presentation.dto.request.DepositHoldRequestDto;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

public record DepositHoldEvent(
        UUID eventId,
        UUID orderId,
        UUID userId,
        BigDecimal amount,
        Instant paymentDeadline,
        UUID cancellationId) {
    public DepositHoldRequestDto toRequest() {
        return new DepositHoldRequestDto(orderId, userId, amount, paymentDeadline, cancellationId);
    }
}

package jabaclass.order.infrastructure.client.user.dto;

import java.math.BigDecimal;
import java.util.UUID;

public record DepositHoldResponseDto(UUID holdId, String status, BigDecimal amount) {
}

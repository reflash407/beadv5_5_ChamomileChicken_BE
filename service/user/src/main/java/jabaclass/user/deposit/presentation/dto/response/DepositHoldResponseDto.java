package jabaclass.user.deposit.presentation.dto.response;

import jabaclass.user.deposit.domain.DepositHold;

import java.math.BigDecimal;
import java.util.UUID;

public record DepositHoldResponseDto(UUID holdId, String status, BigDecimal amount) {
    public static DepositHoldResponseDto from(DepositHold h) {
        return new DepositHoldResponseDto(h.getId(), h.getStatus().name(), h.getAmount());
    }
}

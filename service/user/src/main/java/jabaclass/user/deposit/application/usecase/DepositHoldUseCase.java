package jabaclass.user.deposit.application.usecase;

import jabaclass.user.deposit.presentation.dto.request.DepositHoldRequestDto;
import jabaclass.user.deposit.presentation.dto.response.DepositHoldResponseDto;

import java.util.UUID;

public interface DepositHoldUseCase {
    DepositHoldResponseDto hold(DepositHoldRequestDto request);

    DepositHoldResponseDto capture(DepositHoldRequestDto request);

    DepositHoldResponseDto release(DepositHoldRequestDto request);

    DepositHoldResponseDto refund(DepositHoldRequestDto request);

    DepositHoldResponseDto get(UUID orderId);
}

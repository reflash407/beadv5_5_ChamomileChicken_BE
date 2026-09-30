package jabaclass.payment.presentation.dto.response;

import java.util.UUID;

import jabaclass.payment.domain.model.DepositPayment;

public record PrepareDepositPaymentResponseDto(
	UUID depositPaymentsId
) {
	public static PrepareDepositPaymentResponseDto from(DepositPayment depositPayment) {
		return new PrepareDepositPaymentResponseDto(depositPayment.getId());
	}
}

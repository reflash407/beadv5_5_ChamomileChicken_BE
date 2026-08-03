package jabaclass.payment.presentation.controller;

import java.util.UUID;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import jabaclass.payment.application.usecase.PaymentUseCase;
import jabaclass.payment.common.auth.CurrentUser;
import jabaclass.payment.common.dto.ApiResponseDto;
import jabaclass.payment.presentation.dto.request.ConfirmPaymentRequestDto;
import jabaclass.payment.presentation.dto.response.PaymentResponseDto;
import lombok.RequiredArgsConstructor;

@RestController
@RequiredArgsConstructor
@RequestMapping("/api/v1/payments")
public class PaymentController implements PaymentApi {

	private final PaymentUseCase paymentUseCase;

	@Override
	@PostMapping("/confirm")
	public ResponseEntity<ApiResponseDto<PaymentResponseDto>> confirmPayment(
		@RequestBody ConfirmPaymentRequestDto request, @CurrentUser UUID userId) {
		PaymentResponseDto response = paymentUseCase.confirm(userId, request);
		return ResponseEntity.ok(
			ApiResponseDto.success(
				org.springframework.http.HttpStatus.OK, "PG 결제 승인 성공", response));
	}
}

package jabaclass.payment.presentation.controller;

import java.util.UUID;

import org.springframework.http.ResponseEntity;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jabaclass.payment.common.dto.ApiResponseDto;
import jabaclass.payment.presentation.dto.request.ConfirmPaymentRequestDto;
import jabaclass.payment.presentation.dto.response.PaymentResponseDto;

@Tag(name = "Payment", description = "PG 결제 승인 API")
public interface PaymentApi {

	@Operation(
		summary = "PG 결제 승인",
		description = "Order가 저장한 활성 결제와 PG 금액을 확인한 뒤 Toss 승인을 요청합니다. 주문 상태는 결과 이벤트로 변경됩니다.")
	ResponseEntity<ApiResponseDto<PaymentResponseDto>> confirmPayment(
		ConfirmPaymentRequestDto request, UUID userId);
}

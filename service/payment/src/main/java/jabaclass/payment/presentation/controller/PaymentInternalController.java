package jabaclass.payment.presentation.controller;

import java.util.UUID;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import jabaclass.payment.application.service.PaymentService;
import jabaclass.payment.application.usecase.PaymentUseCase;
import jabaclass.payment.presentation.dto.request.InternalRefundRequestDto;
import jabaclass.payment.presentation.dto.request.PreparePaymentRequestDto;
import jabaclass.payment.presentation.dto.response.InternalRefundResponseDto;
import jabaclass.payment.presentation.dto.response.PaymentResponseDto;
import lombok.RequiredArgsConstructor;

@RestController
@RequestMapping("/api/v1/payments/internal")
@RequiredArgsConstructor
public class PaymentInternalController {

	private final PaymentUseCase paymentUseCase;
	private final PaymentService paymentService;

	@GetMapping("/orders/{orderId}")
	public PaymentResponseDto get(@PathVariable UUID orderId) {
		return paymentService.getByOrderId(orderId);
	}

	@PostMapping("/expire")
	public PaymentResponseDto expire(@RequestBody PreparePaymentRequestDto request) {
		return paymentService.closeOrder(request);
	}

	@PostMapping("/prepare")
	public PaymentResponseDto prepare(@RequestBody PreparePaymentRequestDto request) {
		return paymentUseCase.create(request);
	}

	@PostMapping("/refunds")
	public InternalRefundResponseDto cancel(@RequestBody InternalRefundRequestDto request) {
		return paymentUseCase.cancel(request);
	}
}

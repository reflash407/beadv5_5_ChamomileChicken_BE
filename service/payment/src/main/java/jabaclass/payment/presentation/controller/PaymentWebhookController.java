package jabaclass.payment.presentation.controller;

import java.util.Map;

import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import jabaclass.payment.application.service.PaymentReconciliationService;
import lombok.RequiredArgsConstructor;

/** 웹훅 본문은 사실로 신뢰하지 않고 저장된 paymentKey로 PG를 재조회한다. */
@RestController
@RequiredArgsConstructor
@RequestMapping("/api/v1/payments/webhooks")
public class PaymentWebhookController {

	private final PaymentReconciliationService paymentReconciliationService;

	@PostMapping
	public void receive(@RequestBody Map<String, Object> body) {
		Object data = body.get("data");
		if (!(data instanceof Map<?, ?> event)) {
			return;
		}
		Object key = event.get("paymentKey");
		if (!(key instanceof String paymentKey)) {
			return;
		}
		paymentReconciliationService.reconcileByPaymentKey(paymentKey);
	}
}

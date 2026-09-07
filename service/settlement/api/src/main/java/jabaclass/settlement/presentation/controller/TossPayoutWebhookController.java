package jabaclass.settlement.presentation.controller;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;

import jabaclass.payout.contract.PayoutWebhook;
import jabaclass.payout.contract.PayoutWebhookSignature;
import jabaclass.settlement.application.service.PayoutWebhookReceiptService;
import jabaclass.settlement.common.error.BusinessException;
import jabaclass.settlement.common.error.PayoutErrorCode;

@RestController
public class TossPayoutWebhookController {

	private final PayoutWebhookReceiptService receipts;
	private final ObjectMapper json;
	private final String secret;

	public TossPayoutWebhookController(
		PayoutWebhookReceiptService receipts,
		ObjectMapper mapper,
		@Value("${clients.payout.security-key:${TOSS_PAYOUT_SECURITY_KEY:}}") String secret
	) {
		this.receipts = receipts;
		json = mapper.copy().disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES);
		this.secret = secret;
	}

	@PostMapping(path = "/api/v1/settlements/webhooks/toss-payout", consumes = MediaType.APPLICATION_JSON_VALUE)
	public ResponseEntity<Void> receive(
		@RequestBody byte[] payload,
		@RequestHeader(value = PayoutWebhookSignature.TRANSMISSION_TIME, required = false) String time,
		@RequestHeader(value = PayoutWebhookSignature.SIGNATURE, required = false) String signature
	) {
		if (!PayoutWebhookSignature.verify(payload, time, signature, secret)) {
			throw new BusinessException(PayoutErrorCode.PAYOUT_WEBHOOK_SIGNATURE_INVALID);
		}
		PayoutWebhook webhook;
		try {
			webhook = json.readValue(payload, PayoutWebhook.class);
		} catch (IOException e) {
			throw new BusinessException(PayoutErrorCode.PAYOUT_WEBHOOK_INVALID, e);
		}
		if (webhook == null || !"payout.changed".equals(webhook.eventType()) || webhook.entityBody() == null
			|| webhook.eventId() == null || webhook.eventId().isBlank() || webhook.eventId().length() > 64) {
			throw new BusinessException(PayoutErrorCode.PAYOUT_WEBHOOK_INVALID);
		}
		try {
			receipts.receive(webhook.eventId(), new String(payload, StandardCharsets.UTF_8));
		} catch (DataIntegrityViolationException e) {
			if (!receipts.received(webhook.eventId())) {
				throw e;
			}
		}
		return ResponseEntity.ok().build();
	}
}

package jabaclass.settlement.application.service;

import java.time.Instant;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import jabaclass.settlement.domain.model.payout.PayoutWebhookInbox;
import jabaclass.settlement.domain.repository.PayoutRepository;
import lombok.RequiredArgsConstructor;

@Service
@RequiredArgsConstructor
public class PayoutWebhookReceiptService {

	private final PayoutRepository store;

	@Transactional
	public void receive(String eventId, String payload) {
		if (!store.webhookExists(eventId)) {
			store.insertWebhook(new PayoutWebhookInbox(eventId, payload, Instant.now()));
		}
	}

	public boolean received(String eventId) {
		return store.webhookExists(eventId);
	}
}

package jabaclass.settlement.application.service.payout;

import java.time.Duration;
import java.time.Instant;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import jabaclass.settlement.domain.model.payout.PayoutObservation;
import jabaclass.settlement.domain.model.payout.PayoutStatusChange.Source;
import jabaclass.settlement.domain.model.payout.PayoutWebhookInbox;
import jabaclass.settlement.domain.repository.PayoutRepository;
import lombok.RequiredArgsConstructor;

@Service
@RequiredArgsConstructor
public class PayoutInboxService {

	private final PayoutRepository store;
	private final PayoutObservationService observations;
	private final PayoutPolicy policy;

	@Transactional
	public String payload(String eventId) {
		PayoutWebhookInbox event = store.lockWebhook(eventId);
		Instant now = Instant.now();
		if (event == null || event.getProcessedAt() != null || event.getNextRetryAt().isAfter(now)) {
			return null;
		}
		event.reserveUntil(policy.leaseUntil(now));
		return event.getPayload();
	}

	@Transactional
	public boolean apply(String eventId, String scope, PayoutObservation payout, Instant now, Source source) {
		PayoutWebhookInbox event = store.lockWebhook(eventId);
		if (event == null || event.getProcessedAt() != null) {
			return true;
		}
		return switch (observations.observe(scope, payout, now, source, eventId)) {
			case UNMATCHED -> false;
			case APPLIED -> {
				event.processed(now);
				yield true;
			}
			case MANUAL_REVIEW -> {
				event.retainForReview(now);
				yield true;
			}
		};
	}

	@Transactional
	public void defer(String eventId, String reason, Duration delay, Instant now) {
		PayoutWebhookInbox event = store.lockWebhook(eventId);
		if (event != null && event.getProcessedAt() == null) {
			event.defer(reason, policy.retryAt(now, delay));
		}
	}
}

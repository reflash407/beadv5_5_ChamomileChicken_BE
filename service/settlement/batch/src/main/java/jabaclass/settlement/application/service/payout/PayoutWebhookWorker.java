package jabaclass.settlement.application.service.payout;

import java.time.Duration;
import java.time.Instant;

import org.springframework.stereotype.Service;

import jabaclass.settlement.common.error.BusinessException;
import jabaclass.settlement.common.error.PayoutErrorCode;
import jabaclass.settlement.domain.model.payout.PayoutObservation;
import jabaclass.settlement.domain.model.payout.PayoutStatusChange.Source;
import jabaclass.settlement.application.port.external.PayoutPort;
import jabaclass.settlement.application.exception.PayoutLookupException;
import jabaclass.settlement.application.port.external.TransferRetryDelayPort;
import jabaclass.settlement.domain.repository.PayoutRepository;

@Service
@lombok.RequiredArgsConstructor
public class PayoutWebhookWorker {

	private final PayoutRepository store;
	private final PayoutInboxService inbox;
	private final PayoutPort provider;
	private final PayoutPolicy policy;
	private final TransferRetryDelayPort delay;

	public void process() {
		for (String eventId : store.dueWebhookIds(Instant.now(), policy.workLimit())) {
			String payload = inbox.payload(eventId);
			if (payload == null) {
				continue;
			}
			PayoutObservation event;
			try {
				event = provider.decodeWebhook(payload);
			} catch (BusinessException e) {
				if (e.getErrorCode() != PayoutErrorCode.PAYOUT_WEBHOOK_INVALID) {
					throw e;
				}
				inbox.defer(eventId, "WEBHOOK_PAYLOAD_INVALID", Duration.ofHours(24), Instant.now());
				continue;
			}
			try {
				if (inbox.apply(eventId, provider.scope(), event, Instant.now(), Source.WEBHOOK)) {
					continue;
				}
				if (event.id() != null && !event.id().isBlank()) {
					delay.pause(policy.lookupInterval());
					PayoutObservation confirmed = provider.get(event.id());
					if (event.id().equals(confirmed.id())
						&& (event.refPayoutId() == null || event.refPayoutId().equals(confirmed.refPayoutId()))
						&& inbox.apply(eventId, provider.scope(), confirmed, Instant.now(), Source.WEBHOOK_LOOKUP)) {
						continue;
					}
				}
				inbox.defer(eventId, "WEBHOOK_EVIDENCE_UNMATCHED", Duration.ZERO, Instant.now());
			} catch (PayoutLookupException e) {
				inbox.defer(eventId, "WEBHOOK_LOOKUP_FAILED", e.retryAfter(), Instant.now());
				return;
			}
		}
	}
}

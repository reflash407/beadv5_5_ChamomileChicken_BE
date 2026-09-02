package jabaclass.tosspayoutmock.application.service.payout;

import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;

import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import jabaclass.payout.contract.PayoutWebhook;
import jabaclass.tosspayoutmock.domain.model.payout.MockPayout;
import jabaclass.tosspayoutmock.infrastructure.config.MockTossPayoutProperties;
import jabaclass.tosspayoutmock.infrastructure.persistence.MockTossPayoutStore;
import lombok.RequiredArgsConstructor;

@Service
@Profile("!payout-benchmark")
@RequiredArgsConstructor
public class MockTossPayoutProgressService {

	private final MockTossPayoutStore store;
	private final MockTossPayoutProperties properties;

	@Transactional
	public void progress() {
		Instant now = Instant.now();
		for (MockPayout payout : store.dueTransitions(now)) {
			payout.advance(now, properties.getProcessingDelayMs(), properties.getWebhookDelayMs());
		}
	}

	@Transactional
	public List<Delivery> reserveWebhooks() {
		Instant now = Instant.now();
		return store.dueWebhooks(now).stream().map(payout -> {
			payout.reserveWebhook(now.plusSeconds(60));
			return new Delivery(payout.getSequence(), new PayoutWebhook("payout.changed", payout.getProviderId(),
				payout.getTerminalAt().atOffset(ZoneOffset.UTC), "2022-11-16", "payout", payout.response()));
		}).toList();
	}

	@Transactional
	public void delivered(long sequence) {
		MockPayout payout = store.lock(sequence);
		payout.markWebhookSent(Instant.now());
	}

	public record Delivery(long sequence, PayoutWebhook webhook) {
	}
}

package jabaclass.settlement.application.service.payout;

import java.time.Instant;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import jabaclass.settlement.domain.model.payout.PayoutObservation;
import jabaclass.settlement.domain.model.payout.PayoutItem;
import jabaclass.settlement.domain.model.payout.PayoutItem.Status;
import jabaclass.settlement.domain.repository.PayoutRepository;
import lombok.RequiredArgsConstructor;

@Service
@RequiredArgsConstructor
public class PayoutAuditComparison {

	private final PayoutRepository store;

	@Transactional
	public void compare(LocalDate date, String providerScope, List<PayoutObservation> results) {
		Map<String, PayoutItem> byRef = new HashMap<>();
		Map<String, PayoutItem> byProviderId = new HashMap<>();
		List<PayoutItem> items = store.auditItems(date, date, providerScope);
		for (PayoutItem item : items) {
			byRef.put(item.getRefPayoutId(), item);
			if (item.getProviderPayoutId() != null) {
				byProviderId.put(item.getProviderPayoutId(), item);
			}
		}

		Instant now = Instant.now();
		Set<String> seenReferences = new HashSet<>();
		for (PayoutObservation result : results) {
			PayoutItem local = result.refPayoutId() == null ? byProviderId.get(result.id()) : byRef.get(result.refPayoutId());
			if (local == null) {
				finding("PROVIDER_ONLY", result.refPayoutId(), result.id(), date, now);
				continue;
			}
			if (!seenReferences.add(local.getRefPayoutId())) {
				finding("DUPLICATE_PROVIDER_PAYOUT", local.getRefPayoutId(), result.id(), date, now);
			}
			if (!local.matches(result)) {
				finding("PAYOUT_DETAILS_MISMATCH", local.getRefPayoutId(), result.id(), date, now);
			}
			if (local.getStatus() != result.status()) {
				finding("PAYOUT_STATUS_MISMATCH", local.getRefPayoutId(), result.id(), date, now);
			}
		}
		for (PayoutItem item : items) {
			LocalDate comparisonDate = item.getProviderPayoutDate() == null
				? item.getExpectedPayoutDate() : item.getProviderPayoutDate();
			if (date.equals(comparisonDate) && !seenReferences.contains(item.getRefPayoutId())) {
				String kind = item.getProviderPayoutId() == null ? "UNCONFIRMED_PAYOUT" : "LOCAL_ONLY";
				finding(kind, item.getRefPayoutId(), item.getProviderPayoutId(), date, now);
			}
		}
	}

	private void finding(String kind, String reference, String payoutId, LocalDate date, Instant now) {
		store.recordFinding(kind, reference, payoutId, date, date, now);
	}
}

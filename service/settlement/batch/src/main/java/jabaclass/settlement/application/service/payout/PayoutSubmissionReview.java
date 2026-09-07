package jabaclass.settlement.application.service.payout;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import jabaclass.settlement.application.port.internal.PayoutSubmissionRepository;
import jabaclass.settlement.application.port.internal.PayoutSubmissionRepository.SubmissionBatch;
import jabaclass.settlement.application.port.internal.PayoutSubmissionRepository.SubmissionItem;
import jabaclass.settlement.application.service.payout.PayoutLifecycle.Claim;
import jabaclass.settlement.domain.model.payout.PayoutBatch;
import jabaclass.settlement.domain.model.payout.PayoutFinding;
import jabaclass.settlement.domain.model.payout.PayoutObservation;
import jabaclass.settlement.domain.model.settlement.SettlementStatus;
import lombok.RequiredArgsConstructor;

@Service
@RequiredArgsConstructor
public class PayoutSubmissionReview {

	private static final String TERMINAL_CONFLICT = "PAYOUT_TERMINAL_CONFLICT";
	private static final String PROVIDER_ID_CONFLICT = "PAYOUT_EVIDENCE_MISMATCH";

	private final PayoutSubmissionRepository store;
	private final PayoutSettlementTransitions settlements;

	void terminalConflict(SubmissionBatch batch, List<SubmissionItem> items, List<PayoutObservation> conflicts,
		Instant now
	) {
		reviewConflicts(batch, items, conflicts, TERMINAL_CONFLICT, now);
	}

	@Transactional(propagation = Propagation.REQUIRES_NEW)
	public void providerIdConflict(Claim claim, List<PayoutObservation> responses, Instant now) {
		SubmissionBatch batch = store.lockBatch(claim.id(), claim.token(), PayoutBatch.Status.SENDING);
		if (batch == null) {
			return;
		}
		List<SubmissionItem> items = store.findItems(batch.id());
		Map<String, SubmissionItem> byReference = items.stream()
			.collect(Collectors.toMap(SubmissionItem::reference, Function.identity()));
		Map<String, UUID> owners = store.findProviderIdOwners(responses.stream().map(PayoutObservation::id).toList());
		List<PayoutObservation> conflicts = responses.stream().filter(response -> {
			SubmissionItem item = byReference.get(response.refPayoutId());
			UUID owner = owners.get(response.id());
			return item != null && owner != null && !owner.equals(item.id());
		}).toList();
		reviewConflicts(batch, items, conflicts, PROVIDER_ID_CONFLICT, now);
	}

	private void reviewConflicts(SubmissionBatch batch, List<SubmissionItem> items, List<PayoutObservation> conflicts,
		String code, Instant now
	) {
		Set<String> references = conflicts.stream().map(PayoutObservation::refPayoutId).collect(Collectors.toSet());
		for (PayoutObservation conflict : conflicts) {
			recordFinding(batch, code, conflict.refPayoutId(), conflict.id(), now);
		}
		requireReview(batch, items, references, code, now);
	}

	private void requireReview(SubmissionBatch batch, List<SubmissionItem> items, Set<String> conflictingReferences,
		String code, Instant now
	) {
		List<SubmissionItem> affected = items.stream()
			.filter(item -> !item.status().isTerminal() || conflictingReferences.contains(item.reference()))
			.toList();
		settlements.apply(affected, SettlementStatus.NEEDS_REVIEW, now);
		store.resolve(batch.id(), PayoutBatch.Status.NEEDS_REVIEW, code, null);
	}

	private void recordFinding(SubmissionBatch batch, String kind, String reference, String providerId, Instant now) {
		LocalDate date = batch.expectedPayoutDate();
		String id = PayoutFinding.keyFor(kind, reference, providerId, date, date);
		store.recordFinding(id, kind, reference, providerId, date, now);
	}
}

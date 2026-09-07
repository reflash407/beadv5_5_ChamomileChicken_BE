package jabaclass.settlement.application.service.payout;

import java.time.Instant;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import jabaclass.settlement.application.port.internal.PayoutSubmissionRepository;
import jabaclass.settlement.application.service.payout.PayoutLifecycle.Claim;
import jabaclass.settlement.common.error.BusinessException;
import jabaclass.settlement.common.error.SettlementErrorCode;
import jabaclass.settlement.domain.model.payout.PayoutBatch;
import jabaclass.settlement.domain.model.payout.PayoutItem;
import jabaclass.settlement.domain.model.payout.PayoutItem.Status;
import jabaclass.settlement.domain.model.payout.PayoutObservation;
import jabaclass.settlement.domain.model.settlement.SettlementStatus;
import jabaclass.settlement.domain.repository.PayoutRepository;
import lombok.RequiredArgsConstructor;

@Service
@RequiredArgsConstructor
public class PayoutObservationService {

	private static final String EVIDENCE_MISMATCH = "PAYOUT_EVIDENCE_MISMATCH";
	private static final String TERMINAL_CONFLICT = "PAYOUT_TERMINAL_CONFLICT";

	private final PayoutRepository store;
	private final PayoutSubmissionRepository ids;
	private final PayoutSettlementTransitions settlements;
	private final PayoutPolicy policy;

	@Transactional
	public void recordRecoveryPage(Claim claim, List<PayoutObservation> results, Instant now) {
		PayoutBatch batch = store.lockBatch(claim.id());
		if (batch == null || batch.getStatus() == PayoutBatch.Status.NEEDS_REVIEW || !batch.ownsLease(claim.token())) {
			return;
		}
		List<PayoutItem> items = store.items(claim.id());
		Map<String, PayoutItem> byReference = items.stream()
			.collect(Collectors.toMap(PayoutItem::getRefPayoutId, Function.identity()));
		List<ObservationMatch> matches = results.stream()
			.filter(result -> byReference.containsKey(result.refPayoutId()))
			.map(result -> new ObservationMatch(byReference.get(result.refPayoutId()), result))
			.toList();
		Map<String, UUID> owners = findOwners(matches);
		for (ObservationMatch match : matches) {
			if (match.item().needsObservation(match.result()) && apply(batch, match, owners, now) == Result.MANUAL_REVIEW) {
				return;
			}
		}
		acceptIfAllKnown(batch, items);
	}

	@Transactional
	public Result observe(String scope, PayoutObservation result, Instant now) {
		UUID batchId = store.findBatchByReference(result.refPayoutId(), result.id());
		if (batchId == null) {
			return Result.UNMATCHED;
		}
		PayoutBatch batch = store.lockBatch(batchId);
		if (batch == null || !batch.getProviderScope().equals(scope)) {
			return Result.UNMATCHED;
		}
		if (batch.getStatus() == PayoutBatch.Status.NEEDS_REVIEW) {
			return Result.MANUAL_REVIEW;
		}
		List<PayoutItem> items = store.items(batchId);
		for (PayoutItem item : items) {
			if (referencesItem(item, result)) {
				ObservationMatch match = new ObservationMatch(item, result);
				Result applied = apply(batch, match, findOwners(List.of(match)), now);
				if (applied == Result.APPLIED) {
					acceptIfAllKnown(batch, items);
				}
				return applied;
			}
		}
		return Result.UNMATCHED;
	}

	private Map<String, UUID> findOwners(List<ObservationMatch> matches) {
		List<String> newIds = matches.stream()
			.filter(match -> match.item().getProviderPayoutId() == null && match.matchesRequest())
			.map(match -> match.result().id())
			.distinct()
			.toList();
		return newIds.isEmpty() ? new HashMap<>() : new HashMap<>(ids.findProviderIdOwners(newIds));
	}

	private Result apply(PayoutBatch batch, ObservationMatch match, Map<String, UUID> owners, Instant now) {
		PayoutItem item = match.item();
		PayoutObservation result = match.result();
		if (!result.hasRequiredEvidence()) {
			return Result.UNMATCHED;
		}
		UUID owner = owners.get(result.id());
		if (!match.matchesRequest() || (owner != null && !owner.equals(item.getId()))) {
			review(batch, EVIDENCE_MISMATCH, item, now);
			finding(EVIDENCE_MISMATCH, match, now);
			return Result.MANUAL_REVIEW;
		}
		if (item.conflictsWith(result.status())) {
			review(batch, TERMINAL_CONFLICT, item, now);
			finding(TERMINAL_CONFLICT, match, now);
			return Result.MANUAL_REVIEW;
		}
		if (item.getStatus() == Status.PROCESSING && result.status() == Status.ACCEPTED) {
			item.deferCheck(policy.checkAt(now));
		} else if (!item.getStatus().isTerminal()) {
			applyStatus(item, result, now);
			owners.put(result.id(), item.getId());
		}
		return Result.APPLIED;
	}

	private void applyStatus(PayoutItem item, PayoutObservation result, Instant now) {
		item.observe(result, result.status(), now, policy.checkAt(now));
		SettlementStatus next = switch (result.status()) {
			case SUCCEEDED -> SettlementStatus.COMPLETED;
			case FAILED, CANCELED -> SettlementStatus.FAILED;
			case ACCEPTED, PROCESSING -> SettlementStatus.PENDING;
			default -> throw new BusinessException(SettlementErrorCode.INVALID_SETTLEMENT, "payoutItemId=" + item.getId());
		};
		settlements.applyObserved(List.of(item), next, now);
	}

	void review(PayoutBatch batch, String reason, Instant now) {
		review(batch, reason, null, now);
	}

	private void review(PayoutBatch batch, String reason, PayoutItem conflict, Instant now) {
		batch.resolve(PayoutBatch.Status.NEEDS_REVIEW, reason, null);
		List<PayoutItem> affected = store.items(batch.getId()).stream()
			.filter(item -> !item.getStatus().isTerminal() || item.equals(conflict)).toList();
		settlements.applyObserved(affected, SettlementStatus.NEEDS_REVIEW, now);
	}

	private void acceptIfAllKnown(PayoutBatch batch, List<PayoutItem> items) {
		if (batch.getStatus() != PayoutBatch.Status.NEEDS_REVIEW && items.stream().allMatch(item -> item.getProviderPayoutId() != null)) {
			batch.resolve(PayoutBatch.Status.ACCEPTED, null, null);
		}
	}

	private boolean referencesItem(PayoutItem item, PayoutObservation result) {
		return result.refPayoutId() != null ? item.getRefPayoutId().equals(result.refPayoutId())
			: result.id() != null && result.id().equals(item.getProviderPayoutId());
	}

	private void finding(String kind, ObservationMatch match, Instant now) {
		LocalDate date = match.item().getExpectedPayoutDate();
		store.recordFinding(kind, match.item().getRefPayoutId(), match.result().id(), date, date, now);
	}

	public enum Result { APPLIED, UNMATCHED, MANUAL_REVIEW }

	private record ObservationMatch(PayoutItem item, PayoutObservation result) {
		boolean matchesRequest() {
			return result.hasRequiredEvidence() && item.matches(result);
		}
	}
}

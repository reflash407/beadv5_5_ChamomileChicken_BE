package jabaclass.settlement.application.service.payout;

import java.time.Instant;
import java.util.List;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import jabaclass.settlement.application.port.external.PayoutPort.Submission;
import jabaclass.settlement.application.port.internal.PayoutSubmissionRepository;
import jabaclass.settlement.application.port.internal.PayoutSubmissionRepository.SubmissionBatch;
import jabaclass.settlement.application.port.internal.PayoutSubmissionRepository.SubmissionItem;
import jabaclass.settlement.application.service.payout.PayoutLifecycle.Claim;
import jabaclass.settlement.domain.model.payout.PayoutBatch.Status;
import jabaclass.settlement.domain.model.payout.PayoutItem;
import jabaclass.settlement.domain.model.payout.PayoutObservation;
import jabaclass.settlement.domain.model.payout.PayoutStatusChange;
import jabaclass.settlement.domain.model.payout.PayoutStatusChange.Source;
import jabaclass.settlement.domain.model.settlement.SettlementStatus;
import jabaclass.settlement.domain.repository.PayoutStatusHistory;
import lombok.RequiredArgsConstructor;

@Service
@RequiredArgsConstructor
public class PayoutSubmissionService {

	private final PayoutSubmissionRepository store;
	private final PayoutPolicy policy;
	private final PayoutSettlementTransitions settlements;
	private final PayoutSubmissionReview review;
	private final PayoutStatusHistory history;

	@Transactional(propagation = Propagation.REQUIRES_NEW)
	public void complete(Claim claim, Submission submission, Instant now) {
		SubmissionBatch batch = store.lockBatch(claim.id(), claim.token(), Status.SENDING);
		if (batch == null) {
			return;
		}
		switch (submission.outcome()) {
			case ACCEPTED -> accept(batch, store.findItems(batch.id()), submission.items(), now);
			case REJECTED -> reject(batch, store.findItems(batch.id()), claim.previouslyUncertain(), submission.code(), now);
			case RATE_LIMITED -> store.resolve(batch.id(),
				claim.previouslyUncertain() ? Status.UNKNOWN : Status.PREPARED, submission.code(),
				policy.retryAt(now, submission.retryAfter()));
			case UNCERTAIN -> store.resolve(batch.id(), Status.UNKNOWN, submission.code(),
				policy.retryAt(now, submission.retryAfter()));
		}
	}

	private void accept(SubmissionBatch batch, List<SubmissionItem> items, List<PayoutObservation> responses,
		Instant now
	) {
		PayoutReceiptPlan plan = PayoutReceiptPlan.prepare(items, responses, policy.checkAt(now), policy.retryAt(now));
		if (plan == null) {
			store.resolve(batch.id(), Status.UNKNOWN, "ACCEPTANCE_RESPONSE_MISMATCH", policy.retryAt(now));
			return;
		}
		store.saveReceipts(plan.receipts());
		history.recordAll(plan.receipts().stream().map(receipt -> new PayoutStatusChange(
			receipt.itemId(), receipt.previousStatus(), receipt.status(), Source.POST_RESPONSE,
			receipt.errorCode() == null ? receipt.providerStatus() : receipt.errorCode(), null, now)).toList());
		store.deferChecks(plan.deferredChecks());
		if (!plan.conflicts().isEmpty()) {
			review.terminalConflict(batch, items, plan.conflicts(), now);
			return;
		}
		if (plan.allKnown()) {
			store.resolve(batch.id(), Status.ACCEPTED, null, null);
		}
	}

	private void reject(SubmissionBatch batch, List<SubmissionItem> items, boolean previouslyUncertain,
		String code, Instant now
	) {
		if (previouslyUncertain || items.stream().anyMatch(item -> item.providerId() != null)) {
			store.resolve(batch.id(), Status.UNKNOWN, code, policy.retryAt(now));
			return;
		}
		List<SubmissionItem> rejected = items.stream().filter(item -> !item.status().isTerminal()).toList();
		store.closeItems(rejected.stream().map(SubmissionItem::id).toList(), PayoutItem.Status.NOT_ACCEPTED, code, now);
		history.recordAll(rejected.stream().map(item -> new PayoutStatusChange(
			item.id(), item.status(), PayoutItem.Status.NOT_ACCEPTED, Source.POST_RESPONSE, code, null, now)).toList());
		settlements.apply(rejected, SettlementStatus.FAILED, now);
		store.resolve(batch.id(), Status.REJECTED, code, null);
	}
}

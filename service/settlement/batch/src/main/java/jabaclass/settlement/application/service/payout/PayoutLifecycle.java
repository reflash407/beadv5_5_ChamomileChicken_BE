package jabaclass.settlement.application.service.payout;

import java.time.Duration;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import org.springframework.core.retry.RetryPolicy;
import org.springframework.core.retry.RetryTemplate;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import jabaclass.settlement.application.port.internal.PayoutSubmissionRepository.ProviderIdConflict;
import jabaclass.settlement.domain.model.payout.PayoutBatch;
import jabaclass.settlement.domain.model.payout.PayoutItem;
import jabaclass.settlement.domain.model.payout.PayoutStatusChange;
import jabaclass.settlement.domain.model.payout.PayoutStatusChange.Source;
import jabaclass.settlement.application.port.external.PayoutPort.Submission;
import jabaclass.settlement.domain.model.settlement.SettlementStatus;
import jabaclass.settlement.domain.repository.PayoutRepository;
import jabaclass.settlement.domain.repository.PayoutStatusHistory;
import lombok.RequiredArgsConstructor;

@Service
@RequiredArgsConstructor
public class PayoutLifecycle {

	static final String RETRY_WINDOW_OR_LIMIT = "PAYOUT_RETRY_WINDOW_OR_LIMIT";

	private final RetryTemplate submissionWrites = new RetryTemplate(RetryPolicy.builder()
		.includes(PessimisticLockingFailureException.class)
		.maxRetries(2)
		.delay(Duration.ofMillis(50))
		.build());

	private final PayoutRepository store;
	private final PayoutSettlementTransitions settlements;
	private final PayoutPolicy policy;
	private final PayoutSubmissionService submissions;
	private final PayoutSubmissionReview submissionReview;
	private final PayoutObservationService observations;
	private final PayoutStatusHistory history;

	@Transactional
	public Claim claimSend(UUID id, String scope, Instant now, boolean immediateRetry) {
		PayoutBatch batch = store.lockBatch(id);
		if (batch == null || batch.getLeaseToken() != null
			|| (batch.getStatus() != PayoutBatch.Status.PREPARED
				&& (!immediateRetry || batch.getStatus() != PayoutBatch.Status.UNKNOWN))) {
			return null;
		}
		if (batch.getStatus() == PayoutBatch.Status.PREPARED
			&& batch.getNextRetryAt() != null && batch.getNextRetryAt().isAfter(now)) {
			return null;
		}
		if (!batch.getProviderScope().equals(scope)) {
			observations.review(batch, "PROVIDER_SCOPE_CHANGED", now);
			return null;
		}
		if (!policy.canSend(batch.getFirstSendStartedAt(), batch.getAttemptCount(), now)) {
			if (batch.getStatus() == PayoutBatch.Status.PREPARED) {
				reject(batch, store.items(id), RETRY_WINDOW_OR_LIMIT, now);
			} else {
				observations.review(batch, RETRY_WINDOW_OR_LIMIT, now);
			}
			return null;
		}
		return startIfPreviousPayoutsAreClear(batch, now);
	}

	@Transactional
	public Claim claimRecovery(UUID id, String scope, Instant now) {
		PayoutBatch batch = store.lockBatch(id);
		if (batch == null || !isRecoverable(batch, now)) {
			return null;
		}
		if (!batch.getProviderScope().equals(scope)) {
			observations.review(batch, "PROVIDER_SCOPE_CHANGED", now);
			return null;
		}
		if (batch.getStatus() == PayoutBatch.Status.SENDING) {
			batch.resolve(PayoutBatch.Status.UNKNOWN, "SEND_LEASE_EXPIRED", now);
		}
		UUID token = UUID.randomUUID();
		batch.claim(token, policy.leaseUntil(now));
		Set<String> references = new HashSet<>();
		for (PayoutItem item : store.items(id)) {
			references.add(item.getRefPayoutId());
		}
		return new Claim(batch.getId(), token, batch.getRequestPayload(), batch.getIdempotencyKey(),
			batch.getFirstSendStartedAt(), Set.copyOf(references), true);
	}

	@Transactional
	public Claim claimRecoverySend(Claim recovery, Instant now) {
		PayoutBatch batch = store.lockBatch(recovery.id());
		if (!owns(batch, recovery) || batch.getStatus() != PayoutBatch.Status.UNKNOWN) {
			return null;
		}
		if (!policy.canSend(batch.getFirstSendStartedAt(), batch.getAttemptCount(), now)) {
			observations.review(batch, RETRY_WINDOW_OR_LIMIT, now);
			return null;
		}
		return startIfPreviousPayoutsAreClear(batch, now);
	}

	public void completeSubmission(Claim claim, Submission submission, Instant now) {
		submissionWrites.invoke(() -> persistSubmission(claim, submission, now));
	}

	private void persistSubmission(Claim claim, Submission submission, Instant now) {
		try {
			submissions.complete(claim, submission, now);
		} catch (ProviderIdConflict exception) {
			submissionReview.providerIdConflict(claim, submission.items(), now);
		}
	}

	@Transactional
	public void deferRecovery(Claim claim, Duration delay, Instant now) {
		PayoutBatch batch = store.lockBatch(claim.id());
		if (owns(batch, claim)) {
			batch.resolve(batch.getStatus(), batch.getLastErrorCode(), policy.retryAt(now, delay));
		}
	}

	@Transactional
	public String reserveCheck(UUID id, String scope, Instant now) {
		PayoutItem selected = store.getItem(id);
		if (selected == null) {
			return null;
		}
		PayoutBatch batch = store.lockBatch(selected.getBatchId());
		if (batch == null || batch.getStatus() == PayoutBatch.Status.NEEDS_REVIEW || !batch.getProviderScope().equals(scope)) {
			return null;
		}
		PayoutItem item = store.refreshItem(id);
		if (item.getNextCheckAt() == null || item.getNextCheckAt().isAfter(now) || item.getStatus().isTerminal()) {
			return null;
		}
		item.deferCheck(policy.leaseUntil(now));
		return item.getProviderPayoutId();
	}

	@Transactional
	public void deferCheck(UUID id, Duration delay, Instant now) {
		PayoutItem selected = store.getItem(id);
		if (selected != null) {
			store.lockBatch(selected.getBatchId());
			store.refreshItem(id).deferCheck(policy.retryAt(now, delay));
		}
	}

	private void reject(PayoutBatch batch, List<PayoutItem> items, String code, Instant now) {
		List<PayoutItem> rejected = items.stream().filter(item -> !item.getStatus().isTerminal()).toList();
		history.recordAll(rejected.stream().map(item -> new PayoutStatusChange(
			item.getId(), item.getStatus(), PayoutItem.Status.NOT_ACCEPTED, Source.SEND_LIMIT, code, null, now)).toList());
		rejected.forEach(item -> item.reject(code, now));
		settlements.applyObserved(rejected, SettlementStatus.FAILED, now);
		batch.resolve(PayoutBatch.Status.REJECTED, code, null);
	}

	private Claim startIfPreviousPayoutsAreClear(PayoutBatch batch, Instant now) {
		if (store.lockPreviousBatches(batch.getId()).stream().anyMatch(previous ->
			previous.getStatus() == PayoutBatch.Status.NEEDS_REVIEW)) {
			observations.review(batch, "PREVIOUS_PAYOUT_NEEDS_REVIEW", now);
			return null;
		}
		UUID token = UUID.randomUUID();
		boolean previouslyUncertain = batch.getStatus() == PayoutBatch.Status.UNKNOWN;
		batch.claim(token, policy.leaseUntil(now));
		batch.startSend(now);
		return new Claim(batch.getId(), token, batch.getRequestPayload(), batch.getIdempotencyKey(),
			batch.getFirstSendStartedAt(), Set.of(), previouslyUncertain);
	}

	private static boolean owns(PayoutBatch batch, Claim claim) {
		return batch != null && batch.ownsLease(claim.token());
	}

	private static boolean isRecoverable(PayoutBatch batch, Instant now) {
		if (batch.getLeaseUntil() != null && batch.getLeaseUntil().isAfter(now)) {
			return false;
		}
		return batch.getStatus() == PayoutBatch.Status.SENDING
			|| (batch.getStatus() == PayoutBatch.Status.UNKNOWN
				&& batch.getNextRetryAt() != null && !batch.getNextRetryAt().isAfter(now));
	}

	public record Claim(
		UUID id, UUID token, String payload, String idempotencyKey, Instant firstSendStartedAt,
		Set<String> references, boolean previouslyUncertain
	) {
	}
}

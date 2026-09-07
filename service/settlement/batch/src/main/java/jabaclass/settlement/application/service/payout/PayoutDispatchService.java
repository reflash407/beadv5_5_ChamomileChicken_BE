package jabaclass.settlement.application.service.payout;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

import org.springframework.stereotype.Service;

import jabaclass.settlement.application.port.external.PayoutPort;
import jabaclass.settlement.application.port.external.PayoutPort.Submission;
import jabaclass.settlement.application.port.external.TransferRetryDelayPort;
import jabaclass.settlement.application.service.payout.PayoutLifecycle.Claim;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

@Slf4j
@Service
@RequiredArgsConstructor
public class PayoutDispatchService {

	private final PayoutLifecycle lifecycle;
	private final PayoutPort provider;
	private final PayoutPolicy policy;
	private final TransferRetryDelayPort delay;
	private final PayoutRequestPacer pacer;

	public DispatchResult submitBatch(UUID batchId) {
		for (int attempt = 0; attempt < policy.immediateAttempts(); attempt++) {
			long claimStarted = System.nanoTime();
			Claim claim = lifecycle.claimSend(batchId, provider.scope(), Instant.now(), attempt > 0);
			long claimFinished = System.nanoTime();
			if (claim == null) {
				return null;
			}
			DispatchResult result = submit(claim, claimStarted, claimFinished);
			if (!result.submission().immediateRetry() || attempt + 1 == policy.immediateAttempts()) {
				return result;
			}
			saveResult(result);
			delay.pause(policy.immediateBackoff(attempt));
		}
		return null;
	}

	public Submission send(Claim claim) {
		DispatchResult result = submit(claim, 0L, 0L);
		saveResult(result);
		return result.submission();
	}

	private DispatchResult submit(Claim claim, long claimStarted, long claimFinished) {
		long pacerStarted = System.nanoTime();
		long pacerAcquired = pacer.awaitSlot();
		long pacerFinished = System.nanoTime();
		if (!policy.withinIdempotencyWindow(claim.firstSendStartedAt(), Instant.now())) {
			return new DispatchResult(claim,
				Submission.uncertain(PayoutLifecycle.RETRY_WINDOW_OR_LIMIT, Duration.ZERO, false), System.nanoTime());
		}
		long started = System.nanoTime();
		Submission submission = provider.submit(claim.payload(), claim.idempotencyKey());
		long completed = System.nanoTime();
		log.debug("[PAYOUT_HTTP] elapsedMs={} batchId={} outcome={} code={} startedNs={} completedNs={} "
				+ "claimStartedNs={} claimFinishedNs={} pacerStartedNs={} pacerAcquiredNs={} pacerFinishedNs={}",
			Duration.ofNanos(completed - started).toMillis(), claim.id(), submission.outcome(), submission.code(),
			started, completed, claimStarted, claimFinished, pacerStarted, pacerAcquired, pacerFinished);
		return new DispatchResult(claim, submission, completed);
	}

	public void saveResult(DispatchResult result) {
		Submission submission = result.submission();
		lifecycle.completeSubmission(result.claim(), submission, Instant.now());
		log.info("[PAYOUT] batchId={} submission={} errorCode={}", result.claim().id(), submission.outcome(), submission.code());
	}

	public record DispatchResult(Claim claim, Submission submission, long completedNs) {}
}

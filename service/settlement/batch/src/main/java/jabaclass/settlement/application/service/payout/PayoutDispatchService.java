package jabaclass.settlement.application.service.payout;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import java.util.function.Supplier;

import org.springframework.stereotype.Service;

import jabaclass.settlement.application.port.external.PayoutPort;
import jabaclass.settlement.application.port.external.PayoutPort.Submission;
import jabaclass.settlement.application.port.external.TransferRetryDelayPort;
import jabaclass.settlement.application.service.payout.PayoutLifecycle.Claim;
import jabaclass.settlement.application.service.payout.PayoutSubmissionCircuit.Permit;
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
	private final PayoutSubmissionCircuit circuit;

	public DispatchResult submitBatch(UUID batchId) {
		for (int attempt = 0; attempt < policy.immediateAttempts(); attempt++) {
			boolean immediateRetry = attempt > 0;
			DispatchResult result = submit(() -> lifecycle.claimSend(batchId, provider.scope(), Instant.now(), immediateRetry));
			if (result == null || !result.submission().immediateRetry() || attempt + 1 == policy.immediateAttempts()
				|| circuit.isPaused(provider.scope(), Instant.now())) {
				return result;
			}

			// Release the current lease and persist UNKNOWN before claiming the retry.
			saveResult(result);
			delay.pause(policy.immediateBackoff(attempt));
		}
		return null;
	}

	public Submission resend(Claim recovery) {
		DispatchResult result = submit(() -> lifecycle.claimRecoverySend(recovery, Instant.now()));
		if (result == null) {
			lifecycle.deferRecovery(recovery, Duration.ZERO, Instant.now());
			return null;
		}
		saveResult(result);
		return result.submission();
	}

	private DispatchResult submit(Supplier<Claim> claimSend) {
		String scope = provider.scope();
		if (circuit.isPaused(scope, Instant.now())) {
			return null;
		}

		long pacerStarted = System.nanoTime();
		long pacerAcquired = pacer.awaitSlot();
		long pacerFinished = System.nanoTime();
		Permit permit = circuit.acquire(scope, Instant.now());
		if (permit == null) {
			return null;
		}

		boolean recorded = false;
		try {
			long claimStarted = System.nanoTime();
			Claim claim = claimSend.get();
			long claimFinished = System.nanoTime();
			if (claim == null) {
				return null;
			}
			if (!policy.withinIdempotencyWindow(claim.firstSendStartedAt(), Instant.now())) {
				return new DispatchResult(claim,
					Submission.uncertain(PayoutLifecycle.RETRY_WINDOW_OR_LIMIT, Duration.ZERO, false), System.nanoTime());
			}

			long started = System.nanoTime();
			Submission submission = provider.submit(claim.payload(), claim.idempotencyKey());
			long completed = System.nanoTime();
			recorded = true;
			circuit.record(permit, submission, completed - started, Instant.now());

			log.debug("[PAYOUT_HTTP] elapsedMs={} batchId={} outcome={} code={} startedNs={} completedNs={} "
					+ "claimStartedNs={} claimFinishedNs={} pacerStartedNs={} pacerAcquiredNs={} pacerFinishedNs={}",
				Duration.ofNanos(completed - started).toMillis(), claim.id(), submission.outcome(), submission.code(),
				started, completed, claimStarted, claimFinished, pacerStarted, pacerAcquired, pacerFinished);
			return new DispatchResult(claim, submission, completed);
		} finally {
			if (!recorded) {
				circuit.release(permit);
			}
		}
	}

	public void saveResult(DispatchResult result) {
		Submission submission = result.submission();
		lifecycle.completeSubmission(result.claim(), submission, Instant.now());
		log.info("[PAYOUT] batchId={} submission={} errorCode={}", result.claim().id(), submission.outcome(), submission.code());
	}

	public record DispatchResult(Claim claim, Submission submission, long completedNs) {}
}

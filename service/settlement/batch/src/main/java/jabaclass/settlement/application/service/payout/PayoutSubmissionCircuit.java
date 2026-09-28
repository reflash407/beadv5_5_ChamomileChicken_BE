package jabaclass.settlement.application.service.payout;

import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import jabaclass.settlement.application.port.external.PayoutPort.Submission;
import jabaclass.settlement.application.port.external.PayoutPort.Submission.Outcome;
import jabaclass.settlement.domain.repository.PayoutSubmissionPauseRepository;
import jabaclass.settlement.domain.repository.PayoutSubmissionPauseRepository.Pause;
import lombok.extern.slf4j.Slf4j;

@Slf4j
@Service
public class PayoutSubmissionCircuit {

	private final PayoutSubmissionPauseRepository pauses;
	private final PayoutPolicy policy;
	private final CircuitBreaker breaker;
	private final Duration openDelay;
	private final Duration slowThreshold;

	public PayoutSubmissionCircuit(
		PayoutSubmissionPauseRepository pauses,
		PayoutPolicy policy,
		@Value("${settlement.batch.payout.circuit.window-size:20}") int windowSize,
		@Value("${settlement.batch.payout.circuit.minimum-calls:8}") int minimumCalls,
		@Value("${settlement.batch.payout.circuit.failure-rate:50}") float failureRate,
		@Value("${settlement.batch.payout.circuit.slow-call-rate:50}") float slowCallRate,
		@Value("${settlement.batch.payout.circuit.slow-call-ms:2000}") long slowCallMs,
		@Value("${settlement.batch.payout.circuit.open-ms:60000}") long openMs
	) {
		this.pauses = pauses;
		this.policy = policy;
		this.openDelay = Duration.ofMillis(openMs);
		this.slowThreshold = Duration.ofMillis(slowCallMs);
		this.breaker = CircuitBreaker.of("payout-submit", CircuitBreakerConfig.custom()
			.slidingWindowSize(windowSize)
			.minimumNumberOfCalls(minimumCalls)
			.failureRateThreshold(failureRate)
			.slowCallRateThreshold(slowCallRate)
			.slowCallDurationThreshold(slowThreshold)
			.waitDurationInOpenState(openDelay)
			.permittedNumberOfCallsInHalfOpenState(1)
			.build());
	}

	public Pause pause(String scope) {
		return pauses.find(scope);
	}

	public boolean isPaused(String scope, Instant now) {
		Pause pause = pauses.find(scope);
		return pause != null && pause.nextCheckAt().isAfter(now);
	}

	public Permit acquire(String scope, Instant now) {
		Pause pause = pauses.find(scope);
		if (pause != null && pause.nextCheckAt().isAfter(now)) {
			return null;
		}
		if (!breaker.tryAcquirePermission()) {
			return null;
		}
		if (pause == null) {
			return new Permit(scope, null, null);
		}

		UUID token = UUID.randomUUID();
		try {
			if (pauses.claimProbe(scope, token, now, policy.leaseUntil(now))) {
				return new Permit(scope, token, pause.resumeAt());
			}
		} catch (RuntimeException error) {
			breaker.releasePermission();
			throw error;
		}
		breaker.releasePermission();
		return null;
	}

	public void release(Permit permit) {
		breaker.releasePermission();
		if (permit.probeToken() != null) {
			pauses.finishProbe(permit.scope(), permit.probeToken(), permit.previousResumeAt());
		}
	}

	public void record(Permit permit, Submission submission, long elapsedNs, Instant now) {
		CircuitBreaker.State before = breaker.getState();
		boolean usableResponse = submission.outcome() == Outcome.ACCEPTED || submission.outcome() == Outcome.REJECTED;
		if (submission.transportFailure()) {
			breaker.onError(elapsedNs, TimeUnit.NANOSECONDS, new IOException(submission.code()));
		} else if (usableResponse) {
			breaker.onSuccess(elapsedNs, TimeUnit.NANOSECONDS);
		} else {
			breaker.releasePermission();
		}

		Instant retryAt = now.plus(openDelay);
		if (permit.probeToken() != null) {
			boolean healthy = usableResponse && !submission.transportFailure()
				&& elapsedNs <= slowThreshold.toNanos() && breaker.getState() != CircuitBreaker.State.OPEN;
			Instant nextProbeAt = healthy ? null : later(retryAt, now.plus(submission.retryAfter()));
			pauses.finishProbe(permit.scope(), permit.probeToken(), nextProbeAt);
			log.info("[PAYOUT_CIRCUIT] probe={} resumeAt={}", healthy ? "RECOVERED" : "DEFERRED", nextProbeAt);
		} else if (before != CircuitBreaker.State.OPEN && breaker.getState() == CircuitBreaker.State.OPEN) {
			pauses.postpone(permit.scope(), retryAt);
			log.warn("[PAYOUT_CIRCUIT] state=OPEN resumeAt={}", retryAt);
		}
	}

	private static Instant later(Instant first, Instant second) {
		return first.isAfter(second) ? first : second;
	}

	public record Permit(String scope, UUID probeToken, Instant previousResumeAt) {
	}
}

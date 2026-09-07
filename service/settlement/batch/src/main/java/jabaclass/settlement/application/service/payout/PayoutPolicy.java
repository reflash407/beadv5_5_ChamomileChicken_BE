package jabaclass.settlement.application.service.payout;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import jabaclass.settlement.application.port.external.PayoutPort;
import jabaclass.settlement.common.error.BusinessException;
import jabaclass.settlement.common.error.PayoutErrorCode;

@Component
public class PayoutPolicy {

	public static final int DEFAULT_MAX_PARALLELISM = 16;
	private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
	private final PayoutPort provider;

	private final int immediateAttempts;
	private final int maximumAttempts;
	private final int workLimit;
	private final Duration lease;
	private final Duration retryDelay;
	private final Duration checkDelay;
	private final Duration requestInterval;
	private final Duration lookupInterval;
	private final Duration immediateBackoff;

	public PayoutPolicy(
		PayoutPort provider,
		@Value("${settlement.batch.payout.immediate-attempts:2}") int immediateAttempts,
		@Value("${settlement.batch.payout.maximum-attempts:4}") int maximumAttempts,
		@Value("${settlement.batch.payout.work-limit:100}") int workLimit,
		@Value("${settlement.batch.payout.lease-ms:120000}") long leaseMillis,
		@Value("${settlement.batch.payout.retry-delay-ms:60000}") long retryMillis,
		@Value("${settlement.batch.payout.check-delay-ms:3000000}") long checkMillis,
		@Value("${settlement.batch.payout.request-interval-ms:50}") long requestIntervalMillis,
		@Value("${settlement.batch.payout.lookup-interval-ms:50}") long lookupIntervalMillis,
		@Value("${settlement.batch.payout.immediate-backoff-ms:200}") long immediateBackoffMillis,
		@Value("${clients.transfer.connect-timeout-ms:1000}") int connect,
		@Value("${clients.transfer.read-timeout-ms:5000}") int read
	) {
		if (immediateAttempts < 1 || maximumAttempts < immediateAttempts || workLimit < 1
			|| leaseMillis <= 2L * connect + read || retryMillis < 1 || checkMillis < 1 || requestIntervalMillis < 0 || lookupIntervalMillis < 0
			|| immediateBackoffMillis < 0) {
			throw new BusinessException(PayoutErrorCode.PAYOUT_CONFIGURATION_INVALID);
		}
		this.provider = provider;
		this.immediateAttempts = immediateAttempts;
		this.maximumAttempts = maximumAttempts;
		this.workLimit = workLimit;
		lease = Duration.ofMillis(leaseMillis);
		retryDelay = Duration.ofMillis(retryMillis);
		checkDelay = Duration.ofMillis(checkMillis);
		requestInterval = Duration.ofMillis(requestIntervalMillis);
		lookupInterval = Duration.ofMillis(lookupIntervalMillis);
		immediateBackoff = Duration.ofMillis(immediateBackoffMillis);
	}

	public LocalDate businessDate(Instant instant) {
		return instant.atZone(SEOUL).toLocalDate();
	}

	public boolean canSend(Instant firstSend, int attempts, Instant now) {
		return attempts < maximumAttempts && withinIdempotencyWindow(firstSend, now);
	}

	public boolean withinIdempotencyWindow(Instant firstSend, Instant now) {
		return firstSend == null || now.isBefore(firstSend.plus(provider.idempotencyWindow()));
	}

	public int immediateAttempts() {
		return immediateAttempts;
	}

	public int workLimit() {
		return workLimit;
	}

	public Instant leaseUntil(Instant now) {
		return now.plus(lease);
	}

	public Instant retryAt(Instant now, Duration retryAfter) {
		return now.plus(retryAfter.compareTo(retryDelay) > 0 ? retryAfter : retryDelay);
	}

	public Instant retryAt(Instant now) {
		return now.plus(retryDelay);
	}

	public Duration requestInterval() {
		return requestInterval;
	}

	public Duration lookupInterval() {
		return lookupInterval;
	}

	public Duration immediateBackoff(int retryIndex) {
		return immediateBackoff.multipliedBy(1L << Math.min(retryIndex, 5));
	}

	public Instant checkAt(Instant now) {
		return now.plus(checkDelay);
	}
}

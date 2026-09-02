package jabaclass.settlement.domain.model.payout;

import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.NoArgsConstructor;

@Entity
@Getter
@NoArgsConstructor(access = lombok.AccessLevel.PROTECTED)
@Table(name = "payout_batches", indexes = {
	@Index(name = "idx_payout_batches_retry", columnList = "status,next_retry_at"),
	@Index(name = "idx_payout_batches_lease", columnList = "status,lease_until")
})
public class PayoutBatch {

	public enum Status { PREPARED, SENDING, ACCEPTED, REJECTED, UNKNOWN, NEEDS_REVIEW }

	@Id
	private UUID id;

	@Column(nullable = false, unique = true, updatable = false)
	private String idempotencyKey;

	@Column(nullable = false, columnDefinition = "text", updatable = false)
	private String requestPayload;

	@Column(nullable = false, length = 7, updatable = false)
	private String settlementMonth;

	@Column(nullable = false, updatable = false)
	private LocalDate expectedPayoutDate;

	@Column(nullable = false, updatable = false)
	private String providerScope;

	@Enumerated(EnumType.STRING)
	@Column(nullable = false, length = 24)
	private Status status;

	@Column(nullable = false)
	private int attemptCount;

	private Instant firstSendStartedAt;
	private Instant lastSendStartedAt;
	private Instant nextRetryAt;
	private UUID leaseToken;
	private Instant leaseUntil;
	private String lastErrorCode;

	public PayoutBatch(String month, LocalDate payoutDate, String scope, String payload) {
		id = UUID.randomUUID();
		idempotencyKey = id.toString();
		settlementMonth = month;
		expectedPayoutDate = payoutDate;
		providerScope = scope;
		requestPayload = payload;
		status = Status.PREPARED;
	}

	public void claim(UUID token, Instant until) {
		leaseToken = token;
		leaseUntil = until;
	}

	public void startSend(Instant now) {
		status = Status.SENDING;
		if (firstSendStartedAt == null) {
			firstSendStartedAt = now;
		}
		lastSendStartedAt = now;
		attemptCount++;
	}

	public void resolve(Status next, String error, Instant retryAt) {
		status = next;
		lastErrorCode = error;
		nextRetryAt = retryAt;
		release();
	}

	public boolean ownsLease(UUID token) {
		return token != null && token.equals(leaseToken);
	}

	public void release() {
		leaseToken = null;
		leaseUntil = null;
	}
}

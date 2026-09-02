package jabaclass.settlement.domain.model.payout;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Objects;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import lombok.Getter;
import lombok.NoArgsConstructor;

@Entity
@Getter
@NoArgsConstructor(access = lombok.AccessLevel.PROTECTED)
@Table(name = "payout_items", uniqueConstraints =
	@UniqueConstraint(name = "uk_payout_item_attempt", columnNames = {"settlement_id", "attempt_no"}),
	indexes = {
		@Index(name = "idx_payout_items_batch", columnList = "batch_id"),
		@Index(name = "idx_payout_items_check", columnList = "status,next_check_at"),
		@Index(name = "idx_payout_items_date", columnList = "expected_payout_date"),
		@Index(name = "idx_payout_items_provider_date", columnList = "provider_payout_date")
	})
public class PayoutItem {

	public enum Status {
		AWAITING_ACCEPTANCE, ACCEPTED, PROCESSING, SUCCEEDED, NOT_ACCEPTED, FAILED, CANCELED;

		public boolean isTerminal() {
			return this == SUCCEEDED || this == NOT_ACCEPTED || this == FAILED || this == CANCELED;
		}

		public boolean allowsRetry() {
			return this == NOT_ACCEPTED || this == FAILED;
		}

	}

	@Id
	private UUID id;

	@Column(nullable = false, updatable = false)
	private UUID batchId;

	@Column(nullable = false, updatable = false)
	private UUID settlementId;

	// A nullable unique key protects every unresolved or successful attempt.
	@Column(unique = true)
	private UUID activeSettlementId;

	@Column(nullable = false, updatable = false)
	private int attemptNo;

	@Column(updatable = false)
	private UUID retryOfItemId;

	@Column(nullable = false, unique = true, length = 50, updatable = false)
	private String refPayoutId;

	@Column(name = "toss_payout_id", unique = true, length = 35)
	private String providerPayoutId;

	@Column(nullable = false, updatable = false)
	private String destination;

	@Column(nullable = false, precision = 19, scale = 2, updatable = false)
	private BigDecimal amount;

	@Column(nullable = false, length = 3, updatable = false)
	private String currency;

	@Column(nullable = false, updatable = false)
	private LocalDate expectedPayoutDate;

	private LocalDate providerPayoutDate;

	@Enumerated(EnumType.STRING)
	@Column(nullable = false, length = 24)
	private Status status;

	@Column(length = 40)
	private String providerStatus;

	private Instant nextCheckAt;
	private Instant finalizedAt;
	private String lastErrorCode;
	private boolean retryApproved;

	public PayoutItem(
		UUID batchId, UUID settlementId, UUID reference, String destination, BigDecimal amount, String currency,
		LocalDate payoutDate, UUID retryOfItemId, int attemptNo
	) {
		id = reference;
		this.batchId = batchId;
		this.settlementId = settlementId;
		activeSettlementId = settlementId;
		this.attemptNo = attemptNo;
		this.retryOfItemId = retryOfItemId;
		refPayoutId = reference.toString();
		this.destination = destination;
		this.amount = amount;
		this.currency = currency;
		expectedPayoutDate = payoutDate;
		status = Status.AWAITING_ACCEPTANCE;
	}

	public boolean matches(PayoutObservation result) {
		return matchesRequest(result, providerPayoutId, refPayoutId, destination, amount, currency);
	}

	public static boolean matchesRequest(
		PayoutObservation result, String providerPayoutId, String refPayoutId, String destination, BigDecimal amount,
		String currency
	) {
		return result.id() != null && !result.id().isBlank() && result.id().length() <= 35
			&& (providerPayoutId == null || providerPayoutId.equals(result.id()))
			&& (result.refPayoutId() == null || refPayoutId.equals(result.refPayoutId()))
			&& destination.equals(result.destination()) && currency.equals(result.currency())
			&& result.amount() != null && amount.compareTo(result.amount()) == 0;
	}

	public boolean needsObservation(PayoutObservation result) {
		return providerPayoutId == null || !matches(result) || !Objects.equals(providerStatus, result.providerStatus());
	}

	public boolean conflictsWith(Status observed) {
		return status == Status.NOT_ACCEPTED || (status.isTerminal() && observed.isTerminal() && status != observed);
	}


	public void observe(PayoutObservation result, Status next, Instant now, Instant checkAt) {
		status = next;
		providerPayoutId = result.id();
		providerPayoutDate = result.payoutDate();
		providerStatus = result.providerStatus();
		lastErrorCode = result.errorCode();
		nextCheckAt = next.isTerminal() ? null : checkAt;
		finalizedAt = next.isTerminal() ? now : null;
		if (next == Status.FAILED || next == Status.CANCELED) {
			activeSettlementId = null;
		}
	}

	public void reject(String code, Instant now) {
		status = Status.NOT_ACCEPTED;
		lastErrorCode = code;
		finalizedAt = now;
		activeSettlementId = null;
	}

	public void deferCheck(Instant next) {
		if (!status.isTerminal()) {
			nextCheckAt = next;
		}
	}

	public void approveRetry() {
		retryApproved = true;
	}
}

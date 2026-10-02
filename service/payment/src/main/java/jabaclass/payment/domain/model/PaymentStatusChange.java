package jabaclass.payment.domain.model;

import java.time.Instant;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;

@Entity
@Table(name = "payment_status_history", indexes = @Index(
	name = "idx_payment_status_history_payment", columnList = "payment_id, id"))
public class PaymentStatusChange {

	public enum Reason {
		PAYMENT_PREPARED,
		PAID_WITHOUT_PG,
		APPROVAL_REQUESTED,
		APPROVAL_RESPONSE_UNCERTAIN,
		PG_CONFIRMATION_PENDING,
		PG_STATUS_CONFIRMED,
		PAYMENT_DEADLINE_PASSED,
		CANCELLATION_REQUESTED,
		PG_CANCELLATION_PENDING,
		PG_CANCELLATION_CONFIRMED,
		CANCELLED_WITHOUT_PG
	}

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	@Column(nullable = false, updatable = false)
	private UUID paymentId;

	@Column(updatable = false)
	private UUID cancellationId;

	@Column(length = 24, updatable = false)
	private String previousStatus;

	@Column(nullable = false, length = 24, updatable = false)
	private String nextStatus;

	@Enumerated(EnumType.STRING)
	@Column(nullable = false, length = 40, updatable = false)
	private Reason reason;

	@Column(length = 40, updatable = false)
	private String evidence;

	@Column(nullable = false, updatable = false)
	private Instant changedAt;

	protected PaymentStatusChange() {
	}

	public PaymentStatusChange(UUID paymentId, UUID cancellationId, String previousStatus, String nextStatus,
		Reason reason, String evidence, Instant changedAt
	) {
		this.paymentId = paymentId;
		this.cancellationId = cancellationId;
		this.previousStatus = previousStatus;
		this.nextStatus = nextStatus;
		this.reason = reason;
		this.evidence = evidence;
		this.changedAt = changedAt;
	}
}

package jabaclass.payment.domain.model;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.Objects;
import java.util.UUID;

import jabaclass.payment.common.error.PaymentErrorCode;
import jabaclass.payment.common.error.PaymentException;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import lombok.Getter;

@Entity
@Table(name = "payments")
@Getter
public class Payment extends BaseEntity {

	@Id
	@GeneratedValue(strategy = GenerationType.UUID)
	@Column(name = "id", nullable = false, updatable = false)
	private UUID id;

	@Column(name = "order_id", nullable = false, unique = true)
	private UUID orderId;

	@Column(name = "payment_deadline")
	private java.time.Instant paymentDeadline;

	@Enumerated(EnumType.STRING)
	@Column(name = "payment_method", length = 20)
	private PaymentMethod paymentMethod;

	@Column(name = "pg_amount", nullable = false, precision = 19, scale = 2)
	private BigDecimal pgAmount;

	@Enumerated(EnumType.STRING)
	@Column(name = "payment_status", nullable = false, length = 20)
	private PaymentStatus status;

	@Column(name = "payment_key")
	private String paymentKey;

	@Column(name = "paid_at")
	private LocalDateTime paidAt;

	@Column(name = "refund_id")
	private UUID refundId;

	@Column(name = "pg_cancelled_amount", precision = 19, scale = 2)
	private BigDecimal pgCancelledAmount;

	@Column(name = "pg_cancelled_at")
	private LocalDateTime pgCancelledAt;

	@Version
	@Column(name = "version", nullable = false)
	private Long version;

	protected Payment() {
	}

	public static Payment create(UUID orderId, PaymentMethod paymentMethod, BigDecimal pgAmount) {
		if (orderId == null || pgAmount == null) {
			throw new PaymentException(PaymentErrorCode.INVALID_AMOUNT);
		}
		if (pgAmount.signum() < 0) {
			throw new PaymentException(PaymentErrorCode.INVALID_NEGATIVE_AMOUNT);
		}
		if (pgAmount.signum() > 0 && paymentMethod == null) {
			throw new PaymentException(PaymentErrorCode.PAYMENT_INVALID_STATUS);
		}
		Payment payment = new Payment();
		payment.orderId = orderId;
		payment.paymentMethod = paymentMethod;
		payment.pgAmount = pgAmount;
		payment.status = PaymentStatus.READY;
		if (pgAmount.signum() == 0) {
			payment.markDone(null);
		}
		return payment;
	}

	public static Payment create(
		UUID orderId,
		PaymentMethod method,
		BigDecimal amount,
		java.time.Instant deadline
	) {
		Payment payment = create(orderId, method, amount);
		payment.paymentDeadline = deadline;
		return payment;
	}

	/** 준비 응답이 유실된 주문도 같은 orderId의 새 생성/승인을 차단한다. */
	public static Payment expired(UUID orderId, BigDecimal amount, java.time.Instant deadline) {
		Payment payment = new Payment();
		payment.orderId = orderId;
		payment.pgAmount = amount;
		payment.paymentDeadline = deadline;
		payment.status = PaymentStatus.EXPIRED;
		return payment;
	}

	public void markUnknown() {
		if (status == PaymentStatus.CONFIRMING) {
			status = PaymentStatus.UNKNOWN;
		}
	}

	public void recordApprovedAt(LocalDateTime approvedAt) {
		if (approvedAt != null) {
			this.paidAt = approvedAt;
		}
	}

	public boolean isDone() {
		return status == PaymentStatus.PAID;
	}

	public void beginConfirm(String paymentKey) {
		if (status == PaymentStatus.READY
			&& paymentDeadline != null
			&& !java.time.Instant.now().isBefore(paymentDeadline)) {
			throw new PaymentException(PaymentErrorCode.PAYMENT_INVALID_STATUS);
		}
		if (status != PaymentStatus.READY
			&& status != PaymentStatus.CONFIRMING
			&& status != PaymentStatus.UNKNOWN) {
			throw new PaymentException(PaymentErrorCode.PAYMENT_INVALID_STATUS);
		}
		if (paymentKey == null || paymentKey.isBlank()) {
			throw new PaymentException(PaymentErrorCode.PAYMENT_CONFIRM_FAILED);
		}
		if (this.paymentKey != null && !this.paymentKey.equals(paymentKey)) {
			throw new PaymentException(PaymentErrorCode.PAYMENT_INVALID_STATUS);
		}
		this.paymentKey = paymentKey;
		this.status = PaymentStatus.CONFIRMING;
	}

	public void markDone(String paymentKey) {
		if (status == PaymentStatus.PAID) {
			return;
		}
		if (status != PaymentStatus.READY
			&& status != PaymentStatus.CONFIRMING
			&& status != PaymentStatus.UNKNOWN) {
			throw new PaymentException(PaymentErrorCode.PAYMENT_INVALID_STATUS);
		}
		this.paymentKey = paymentKey;
		this.status = PaymentStatus.PAID;
		this.paidAt = LocalDateTime.now(java.time.ZoneOffset.UTC);
	}

	public void markFailed() {
		if (status != PaymentStatus.READY
			&& status != PaymentStatus.CONFIRMING
			&& status != PaymentStatus.UNKNOWN) {
			throw new PaymentException(PaymentErrorCode.PAYMENT_INVALID_STATUS);
		}
		status = PaymentStatus.FAILED;
	}

	public void markCancelled(UUID refundId, BigDecimal amount, LocalDateTime cancelledAt) {
		if (status == PaymentStatus.CANCELLED
			&& Objects.equals(this.refundId, refundId)
			&& this.pgCancelledAmount != null
			&& this.pgCancelledAmount.compareTo(amount) == 0) {
			return;
		}
		if (status != PaymentStatus.PAID
			|| refundId == null
			|| amount == null
			|| amount.signum() < 0
			|| amount.compareTo(pgAmount) > 0) {
			throw new PaymentException(PaymentErrorCode.PAYMENT_INVALID_STATUS);
		}
		this.status = PaymentStatus.CANCELLED;
		this.refundId = refundId;
		this.pgCancelledAmount = amount;
		this.pgCancelledAt =
			cancelledAt == null ? LocalDateTime.now(java.time.ZoneOffset.UTC) : cancelledAt;
	}

	public void expire() {
		if (status != PaymentStatus.READY) {
			throw new PaymentException(PaymentErrorCode.PAYMENT_INVALID_STATUS);
		}
		status = PaymentStatus.EXPIRED;
	}
}

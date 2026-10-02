package jabaclass.payment.domain.model;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.UUID;

import jabaclass.payment.common.error.PaymentErrorCode;
import jabaclass.payment.common.error.PaymentException;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Getter;

@Entity
@Table(name = "payment_cancellations")
@Getter
public class PaymentCancellation {

	// Toss 보장 기간 15일 안에서 하루의 여유를 두고 자동 POST를 중단한다.
	private static final Duration SEND_WINDOW = Duration.ofDays(14);

	@Id
	@Column(name = "id", nullable = false, updatable = false)
	private UUID id;

	@Column(name = "order_id", nullable = false, unique = true, updatable = false)
	private UUID orderId;

	@Column(name = "payment_id", nullable = false, updatable = false)
	private UUID paymentId;

	@Column(name = "pg_refund_amount", nullable = false, precision = 19, scale = 2)
	private BigDecimal pgRefundAmount;

	@Enumerated(EnumType.STRING)
	@Column(name = "cancellation_status", nullable = false, length = 20)
	private PaymentCancellationStatus status;

	@Column(name = "requested_at", nullable = false)
	private LocalDateTime requestedAt;

	@Column(name = "send_until", nullable = false, updatable = false)
	private Instant sendUntil;

	@Column(name = "processed_at")
	private LocalDateTime processedAt;

	@Column(name = "order_refund_id", unique = true)
	private UUID orderRefundId;

	private String pgTransactionKey;
	private String lastError;
	private int attemptCount;
	@jakarta.persistence.Version
	private Long version;

	protected PaymentCancellation() {
	}

	public static PaymentCancellation create(UUID orderId, UUID paymentId, BigDecimal pgRefundAmount) {
		if (orderId == null
			|| paymentId == null
			|| pgRefundAmount == null
			|| pgRefundAmount.signum() < 0) {
			throw new PaymentException(PaymentErrorCode.REFUND_REQUEST_INVALID);
		}
		Instant requested = Instant.now();
		PaymentCancellation cancellation = new PaymentCancellation();
		cancellation.id = UUID.randomUUID();
		cancellation.orderId = orderId;
		cancellation.paymentId = paymentId;
		cancellation.pgRefundAmount = pgRefundAmount;
		cancellation.status = PaymentCancellationStatus.PENDING;
		cancellation.requestedAt = LocalDateTime.ofInstant(requested, ZoneOffset.UTC);
		cancellation.sendUntil = requested.plus(SEND_WINDOW);
		return cancellation;
	}

	public void linkOrderRefund(UUID id) {
		if (orderRefundId != null && !orderRefundId.equals(id)) {
			throw new PaymentException(PaymentErrorCode.REFUND_CANCELLATION_CONFLICT);
		}
		orderRefundId = id;
	}

	public boolean canSendAt(Instant now) {
		return now.isBefore(sendUntil);
	}

	public void unknown(String error) {
		status = PaymentCancellationStatus.UNKNOWN;
		lastError = error;
		attemptCount++;
	}

	public void recordTransaction(String key) {
		pgTransactionKey = key;
	}

	public void complete(LocalDateTime processedAt) {
		if (status == PaymentCancellationStatus.COMPLETED) {
			return;
		}
		if (status == PaymentCancellationStatus.FAILED) {
			throw new PaymentException(PaymentErrorCode.PAYMENT_INVALID_STATUS);
		}
		status = PaymentCancellationStatus.COMPLETED;
		this.processedAt = processedAt == null ? LocalDateTime.now() : processedAt;
	}
}

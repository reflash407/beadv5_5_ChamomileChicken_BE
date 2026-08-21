package jabaclass.order.domain.model;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.UUID;

import jabaclass.order.application.exception.OrderResourceRejectedException;
import jabaclass.order.common.error.BusinessException;
import jabaclass.order.application.exception.OrderErrorCode;
import jabaclass.order.common.model.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import jakarta.persistence.Version;
import lombok.Getter;

/** 주문과 서버 확정 가격의 스냅샷. 취소 상세는 OrderRefund 소유다. */
@Entity
@Table(
	name = "orders",
	uniqueConstraints =
	@UniqueConstraint(
		name = "uq_order_request",
		columnNames = {"user_id", "request_key"}))
@Getter
public class Order extends BaseEntity {

	@Column(nullable = false)
	private UUID productId;

	@Column(nullable = false)
	private UUID productScheduleId;

	private UUID sellerId;

	@Column(nullable = false)
	private UUID userId;

	@Column(nullable = false)
	private Integer quantity;

	@Column(precision = 19, scale = 2)
	private BigDecimal unitPrice;

	/** 고객이 실제로 부담하는 예치금과 PG 청구액의 합계. */
	@Column(precision = 19, scale = 2)
	private BigDecimal totalAmount;

	@Column(precision = 19, scale = 2)
	private BigDecimal originalAmount;

	@Column(precision = 19, scale = 2)
	private BigDecimal roundingAdjustmentAmount;

	@Column(precision = 19, scale = 2)
	private BigDecimal sellerDiscountAmount;

	@Column(precision = 19, scale = 2)
	private BigDecimal platformDiscountAmount;

	@Column(precision = 19, scale = 2)
	private BigDecimal sellerGrossAmount;

	@Column(precision = 19, scale = 2)
	private BigDecimal depositAmount;

	@Column(precision = 19, scale = 2)
	private BigDecimal pgAmount;

	private UUID paymentId;

	/** Payment가 원천인 마지막 관측 상태. 프론트 재결제 안내에만 사용하는 스냅샷이다. */
	@Column(name = "payment_status_snapshot")
	private String paymentStatusSnapshot;

	public void observePayment(String status) {
		if ("READY".equals(status) && paymentStatusSnapshot != null) {
			return;
		}
		paymentStatusSnapshot = status;
	}

	public boolean requiresPgPayment() {
		return isPending()
			&& "READY".equals(paymentStatusSnapshot)
			&& paymentId != null
			&& pgAmount != null
			&& pgAmount.signum() > 0
			&& (paymentDeadline == null || Instant.now().isBefore(paymentDeadline));
	}

	private LocalDateTime paidAt;
	private String productName;
	private LocalDateTime classStartAt;

	@Column(name = "request_key")
	private String requestKey;

	private String requestFingerprint;

	@Column(precision = 19, scale = 2)
	private BigDecimal expectedPrice;

	@Column(name = "expected_pg_amount", precision = 19, scale = 2)
	private BigDecimal expectedPgAmount;

	@Column(precision = 19, scale = 2)
	private BigDecimal requestedDepositAmount;

	private String paymentMethod;
	private Instant paymentDeadline;

	private Instant nextAttemptAt;

	@Column(length = 500)
	private String workflowError;

	/** 결제 결과로 결정되는 주문 상태. 재고·포인트 후속 처리 상태는 각 서비스가 소유한다. */
	@Enumerated(EnumType.STRING)
	@Column(nullable = false, length = 20)
	private OrderStatus status;

	@Version
	@Column(nullable = false)
	private Long version;

	protected Order() {
	}

	public static Order pending(
		UUID user,
		UUID product,
		UUID schedule,
		int count,
		BigDecimal expected,
		BigDecimal expectedPgAmount,
		BigDecimal deposit,
		String method,
		String key,
		String fingerprint,
		Instant deadline
	) {
		if (user == null
			|| product == null
			|| schedule == null
			|| count <= 0
			|| expected == null
			|| expected.signum() < 0
			|| deposit == null
			|| deposit.signum() < 0
			|| deposit.scale() > 2
			|| key == null
			|| key.isBlank()
			|| key.length() > 128) {
			throw new BusinessException(OrderErrorCode.ORDER_REQUEST_INVALID);
		}
		Order o = new Order();
		o.userId = user;
		o.productId = product;
		o.productScheduleId = schedule;
		o.quantity = count;
		if (method != null && !"TOSS".equals(method)) {
			throw new BusinessException(OrderErrorCode.ORDER_PAYMENT_METHOD_UNSUPPORTED);
		}
		o.expectedPrice = expected;
		o.expectedPgAmount = expectedPgAmount;
		o.requestedDepositAmount = deposit;
		o.paymentMethod = method == null ? "TOSS" : method;
		o.requestKey = key;
		o.requestFingerprint = fingerprint;
		o.paymentDeadline = deadline;
		o.status = OrderStatus.PENDING;
		return o;
	}

	public void quote(OrderPriceSnapshot price) {
		if (!isPending() || pgAmount != null) {
			return;
		}
		CheckoutAmounts amounts =
			CheckoutAmounts.calculate(price, productId, productScheduleId, quantity, requestedDepositAmount);
		if (expectedPrice.compareTo(price.unitPrice()) != 0
			|| (expectedPgAmount != null && expectedPgAmount.compareTo(amounts.pgAmount()) != 0)) {
			throw new OrderResourceRejectedException(OrderErrorCode.ORDER_CHECKOUT_AMOUNT_CHANGED);
		}

		sellerId = price.sellerId();
		unitPrice = price.unitPrice();
		originalAmount = price.originalAmount();
		sellerDiscountAmount = price.sellerDiscountAmount();
		roundingAdjustmentAmount = amounts.roundingAdjustmentAmount();
		platformDiscountAmount = price.platformDiscountAmount().add(roundingAdjustmentAmount);
		sellerGrossAmount = price.sellerGrossAmount();
		productName = price.productName();
		classStartAt = price.classStartAt();
		depositAmount = amounts.depositAmount();
		pgAmount = amounts.pgAmount();
		totalAmount = amounts.totalAmount();
	}

	public boolean isOwnedBy(UUID user) {
		return userId.equals(user);
	}

	public boolean isPending() {
		return status == OrderStatus.PENDING;
	}

	public void attachPayment(UUID id) {
		validatePaymentId(id);
		paymentId = id;
	}

	public void validatePaymentId(UUID id) {
		if (id == null || (paymentId != null && !paymentId.equals(id))) {
			throw new BusinessException(OrderErrorCode.ORDER_PAYMENT_MISMATCH);
		}
	}

	public boolean canConfirm(UUID id, UUID user, BigDecimal amount) {
		return isOwnedBy(user)
			&& paymentId != null
			&& paymentId.equals(id)
			&& pgAmount != null
			&& pgAmount.signum() > 0
			&& pgAmount.compareTo(amount) == 0
			&& (isPending() || status == OrderStatus.PAID);
	}

	public void pay(LocalDateTime at) {
		if (status != OrderStatus.PENDING) {
			throw new BusinessException(OrderErrorCode.ORDER_PAYMENT_STATE_CONFLICT);
		}
		status = OrderStatus.PAID;
		paidAt = at == null ? LocalDateTime.now(ZoneOffset.UTC) : at;
	}

	public void compensate(boolean expired) {
		if (isPending()) {
			status = expired ? OrderStatus.EXPIRED : OrderStatus.FAILED;
		}
	}

	public boolean canCancel() {
		return status == OrderStatus.PAID;
	}

	public void retryLater(String error) {
		if (!isPending()) {
			return;
		}
		workflowError = error == null ? null : error.substring(0, Math.min(500, error.length()));
		nextAttemptAt = Instant.now().plusSeconds(15);
	}

	public void rejectPreparation(String errorCode) {
		compensate(false);
		workflowError = errorCode;
		nextAttemptAt = null;
	}

	public String getCheckoutRejectionCode() {
		return status == OrderStatus.FAILED ? workflowError : null;
	}

	public void clearError() {
		workflowError = null;
		nextAttemptAt = null;
	}
}

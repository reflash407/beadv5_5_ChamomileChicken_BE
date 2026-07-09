package jabaclass.settlement.domain.model.settlement;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.UUID;

import jabaclass.settlement.common.error.BusinessException;
import jabaclass.settlement.common.error.SettlementErrorCode;
import jabaclass.settlement.domain.model.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

@Getter
@Entity
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@Table(
	name = "settlement_targets",
	uniqueConstraints =
	@UniqueConstraint(
		name = "uq_settlement_order_type",
		columnNames = {"order_id", "target_type"}),
	indexes = {
		@Index(
			name = "idx_settlement_targets_batch_cursor",
			columnList = "target_type, calculation_status, occurred_at, id"),
		@Index(
			name = "idx_settlement_targets_payment_type",
			columnList = "payment_id, target_type"),
		@Index(name = "idx_settlement_targets_seller_month", columnList = "seller_id, settlement_month")
	})
public class SettlementTarget extends BaseEntity {

	@Column(name = "source_event_id", nullable = false, unique = true, updatable = false)
	private UUID sourceEventId;

	@Column(name = "source_operation_id", unique = true, updatable = false)
	private String sourceOperationId;

	private UUID orderCancellationId;

	@Column(precision = 19, scale = 2)
	private BigDecimal originalAmount;

	/** 판매자 부담 상품/쿠폰 할인 합계. 원천 Order가 부담 주체별로 확정한다. */
	@Column(precision = 19, scale = 2)
	private BigDecimal sellerDiscountAmount;

	/** 플랫폼 부담 상품/쿠폰 할인 및 절사 보전 합계. */
	@Column(precision = 19, scale = 2)
	private BigDecimal platformDiscountAmount;

	/** 주문/실제 취소 수량. 현재 수량 부분취소는 지원하지 않는다. */
	private int quantity;

	@Column(name = "settlement_month", nullable = false, length = 7)
	private String settlementMonth;

	@Column(name = "seller_id", nullable = false)
	private UUID sellerId;

	@Column(name = "order_id", nullable = false)
	private UUID orderId;

	@Column(name = "payment_id")
	private UUID paymentId;

	@Column(name = "refund_id")
	private UUID refundId;

	@Column(name = "product_id", nullable = false)
	private UUID productId;

	@Enumerated(EnumType.STRING)
	@Column(name = "target_type", nullable = false, length = 20)
	private SettlementTargetType targetType;

	@Column(name = "settlement_base_amount", nullable = false, precision = 19, scale = 2)
	private BigDecimal settlementBaseAmount;

	@Column(name = "occurred_at", nullable = false)
	private LocalDateTime occurredAt;

	@Enumerated(EnumType.STRING)
	@Column(name = "calculation_status", nullable = false, length = 20)
	private SettlementTargetCalculationStatus calculationStatus;

	@Column(name = "calculation_exception_run_id")
	private UUID calculationExceptionRunId;

	@Column(name = "calculation_completed_at")
	private LocalDateTime calculationCompletedAt;

	/** 계산을 보류한 업무 사유. DB 장애는 청크 롤백으로 처리하고 이 필드에 숨기지 않는다. */
	@Column(name = "calculation_failed_reason", length = 500)
	private String calculationFailedReason;

	private SettlementTarget(
		UUID sourceEventId,
		String settlementMonth,
		UUID sellerId,
		UUID orderId,
		UUID paymentId,
		UUID refundId,
		UUID productId,
		SettlementTargetType targetType,
		BigDecimal settlementBaseAmount,
		LocalDateTime occurredAt
	) {
		validateRequiredId(sourceEventId, "이벤트 ID");
		validateSettlementMonth(settlementMonth);
		validateRequiredId(sellerId, "판매자 ID");
		validateRequiredId(orderId, "주문 ID");
		validateRequiredId(productId, "상품 ID");
		validateTargetType(targetType);
		validateAmount(settlementBaseAmount, "정산 기준 금액");
		validateOccurredAt(occurredAt);
		validateReferenceIds(targetType, paymentId, refundId);

		this.sourceEventId = sourceEventId;
		this.settlementMonth = settlementMonth;
		this.sellerId = sellerId;
		this.orderId = orderId;
		this.paymentId = paymentId;
		this.refundId = refundId;
		this.productId = productId;
		this.targetType = targetType;
		this.settlementBaseAmount = settlementBaseAmount;
		this.occurredAt = occurredAt;
		this.calculationStatus = SettlementTargetCalculationStatus.PENDING;
	}

	public static SettlementTarget forPayment(
		UUID sourceEventId,
		String settlementMonth,
		UUID sellerId,
		UUID orderId,
		UUID paymentId,
		UUID productId,
		BigDecimal settlementBaseAmount,
		LocalDateTime occurredAt
	) {
		return new SettlementTarget(
			sourceEventId,
			settlementMonth,
			sellerId,
			orderId,
			paymentId,
			null,
			productId,
			SettlementTargetType.PAYMENT,
			settlementBaseAmount,
			occurredAt
		);
	}

	public static SettlementTarget forRefund(
		UUID sourceEventId,
		String settlementMonth,
		UUID sellerId,
		UUID orderId,
		UUID paymentId,
		UUID refundId,
		UUID productId,
		BigDecimal settlementBaseAmount,
		LocalDateTime occurredAt
	) {
		if (settlementBaseAmount == null) {
			throw new BusinessException(SettlementErrorCode.INVALID_SETTLEMENT_AMOUNT);
		}
		return new SettlementTarget(
			sourceEventId,
			settlementMonth,
			sellerId,
			orderId,
			paymentId,
			refundId,
			productId,
			SettlementTargetType.REFUND,
			settlementBaseAmount.abs().negate(),
			occurredAt
		);
	}

	public void source(
		String operationId,
		UUID cancellationId,
		BigDecimal original,
		BigDecimal sellerDiscount,
		BigDecimal platformDiscount,
		int quantity
	) {
		if (operationId == null || operationId.isBlank()) {
			throw new BusinessException(SettlementErrorCode.INVALID_SETTLEMENT_TARGET, "업무 원천 키 필수");
		}
		if (quantity <= 0) {
			throw new BusinessException(SettlementErrorCode.INVALID_SETTLEMENT_TARGET, "정산 원천 수량은 양수여야 합니다.");
		}
		if (targetType == SettlementTargetType.REFUND && cancellationId == null) {
			throw new BusinessException(SettlementErrorCode.REFUND_TRACKING_ID_MISSING);
		}
		this.sourceOperationId = operationId;
		this.orderCancellationId = cancellationId;
		this.originalAmount = original;
		this.sellerDiscountAmount = sellerDiscount;
		this.platformDiscountAmount = platformDiscount;
		this.quantity = quantity;
	}

	private void validateSettlementMonth(String settlementMonth) {
		if (settlementMonth == null || settlementMonth.isBlank()) {
			throw new BusinessException(SettlementErrorCode.INVALID_SETTLEMENT_TARGET, "정산월은 비어 있을 수 없습니다.");
		}
	}

	private void validateRequiredId(UUID id, String fieldName) {
		if (id == null) {
			throw new BusinessException(SettlementErrorCode.INVALID_SETTLEMENT_TARGET, fieldName + "는 null일 수 없습니다.");
		}
	}

	private void validateTargetType(SettlementTargetType targetType) {
		if (targetType == null) {
			throw new BusinessException(SettlementErrorCode.INVALID_SETTLEMENT_TARGET, "정산 대상 타입은 null일 수 없습니다.");
		}
	}

	private void validateAmount(BigDecimal amount, String fieldName) {
		if (amount == null) {
			throw new BusinessException(SettlementErrorCode.INVALID_SETTLEMENT_TARGET, fieldName + "은 null일 수 없습니다.");
		}
	}

	private void validateOccurredAt(LocalDateTime occurredAt) {
		if (occurredAt == null) {
			throw new BusinessException(SettlementErrorCode.INVALID_SETTLEMENT_TARGET, "발생 시각은 null일 수 없습니다.");
		}
	}

	private void validateReferenceIds(
		SettlementTargetType targetType, UUID paymentId, UUID refundId) {
		if (targetType == SettlementTargetType.PAYMENT && paymentId == null) {
			throw new BusinessException(SettlementErrorCode.INVALID_SETTLEMENT_TARGET, "결제 정산 대상은 결제 ID가 필요합니다.");
		}
		if (targetType == SettlementTargetType.REFUND && (refundId == null || paymentId == null)) {
			throw new BusinessException(SettlementErrorCode.REFUND_TRACKING_ID_MISSING);
		}
	}
}

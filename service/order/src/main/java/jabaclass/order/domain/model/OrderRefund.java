package jabaclass.order.domain.model;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.UUID;

import jabaclass.order.common.error.BusinessException;
import jabaclass.order.application.exception.OrderErrorCode;
import jabaclass.order.common.model.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import lombok.Getter;

/** 주문 취소 정책과 PG 처리 결과. 재고·포인트 반환 상태는 각 참가 서비스가 소유한다. */
@Entity
@Table(name = "order_refunds")
@Getter
public class OrderRefund extends BaseEntity {

	public enum Status {
		/** 요청시 정책을 고정했고 PG 결과를 확인 중이다. */
		PROCESSING,
		/** PG 취소 성공을 반영하고 재고·포인트 반환 이벤트를 같은 트랜잭션에 저장했다. */
		COMPLETED,
		/** 외부에서 확정 거절. 자동으로 새 환불을 만들지 않는다. */
		FAILED
	}

	@Column(nullable = false, unique = true)
	private UUID orderId;

	@Column(nullable = false)
	private LocalDateTime requestedAt;

	/** 최초 환불 정책 판정에 사용한 날짜. 이후 상품 일정 변경으로 재계산하지 않는다. */
	private LocalDate classStartDate;

	public void snapshotClassDate(LocalDate date) {
		classStartDate = date;
	}

	@Column(nullable = false, precision = 5, scale = 4)
	private BigDecimal refundRate;

	@Column(nullable = false, precision = 19, scale = 2)
	private BigDecimal totalRefundAmount;

	@Column(nullable = false, precision = 19, scale = 2)
	private BigDecimal pgRefundAmount;

	@Column(nullable = false, precision = 19, scale = 2)
	private BigDecimal depositRefundAmount;

	@Column(nullable = false, precision = 19, scale = 2)
	private BigDecimal sellerGrossReversalAmount;

	@Column(precision = 19, scale = 2)
	private BigDecimal platformDiscountReversalAmount;

	/** 환불율 계산과 실제 실행 가능한 반환액 사이의 절사 차이. */
	@Column(precision = 19, scale = 2)
	private BigDecimal refundRoundingAdjustmentAmount;

	private UUID refundId;
	private LocalDateTime refundedAt;

	@Enumerated(EnumType.STRING)
	@Column(nullable = false)
	private Status status;

	@Version
	private Long version;

	protected OrderRefund() {
	}

	public static OrderRefund create(Order order, BigDecimal rate) {
		if (!order.canCancel()
			|| rate == null
			|| rate.signum() <= 0
			|| rate.compareTo(BigDecimal.ONE) > 0) {
			throw new BusinessException(OrderErrorCode.ORDER_REFUND_POLICY_CONFLICT);
		}
		OrderRefund c = new OrderRefund();
		c.orderId = order.getId();
		c.requestedAt = LocalDateTime.now(ZoneOffset.UTC);
		c.refundRate = rate;
		BigDecimal calculatedCustomerRefund =
			order.getTotalAmount().multiply(rate).setScale(2, RoundingMode.DOWN);
		c.pgRefundAmount =
			order.getPgAmount().multiply(rate).setScale(0, RoundingMode.DOWN).setScale(2);
		c.depositRefundAmount =
			calculatedCustomerRefund
				.subtract(c.pgRefundAmount)
				.max(BigDecimal.ZERO)
				.min(order.getDepositAmount());
		c.totalRefundAmount = c.pgRefundAmount.add(c.depositRefundAmount);
		c.platformDiscountReversalAmount =
			order.getPlatformDiscountAmount().multiply(rate).setScale(2, RoundingMode.DOWN);
		// 실행 금액과 보전액을 합쳐 원천 금액 등식을 보존한다. 전액 취소는 원매출과 정확히 반대다.
		c.sellerGrossReversalAmount = c.totalRefundAmount.add(c.platformDiscountReversalAmount);
		c.refundRoundingAdjustmentAmount =
			order.getSellerGrossAmount()
				.multiply(rate)
				.setScale(2, RoundingMode.DOWN)
				.subtract(c.sellerGrossReversalAmount);
		c.status = Status.PROCESSING;
		return c;
	}

	public void refunded(UUID id, LocalDateTime at) {
		if (status == Status.PROCESSING) {
			refundId = id;
			refundedAt = at;
			status = Status.COMPLETED;
		}
	}

	public void failed() {
		status = Status.FAILED;
	}
}

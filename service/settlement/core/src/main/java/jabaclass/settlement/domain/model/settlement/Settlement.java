package jabaclass.settlement.domain.model.settlement;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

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
	name = "settlements",
	indexes = {
		@Index(name = "idx_settlements_month_status", columnList = "settlement_month, status")
	},
	uniqueConstraints =
	@UniqueConstraint(
		name = "uk_settlements_seller_month",
		columnNames = {"seller_id", "settlement_month"}))
public class Settlement extends BaseEntity {

	@Column(name = "seller_id", nullable = false)
	private UUID sellerId;

	/** 형식: yyyy-MM 예: 2026-03 */
	@Column(name = "settlement_month", nullable = false, length = 7)
	private String settlementMonth;

	@Column(name = "original_amount", nullable = false, precision = 19, scale = 2)
	private BigDecimal originalAmount;

	@Column(name = "fee_amount", nullable = false, precision = 19, scale = 2)
	private BigDecimal feeAmount;

	@Column(name = "fee_rate", nullable = false, precision = 10, scale = 6)
	private BigDecimal feeRate;

	@Column(name = "settlement_amount", nullable = false, precision = 19, scale = 2)
	private BigDecimal settlementAmount;

	@Column(nullable = false)
	private long calculationCount;

	@JdbcTypeCode(SqlTypes.JSON)
	@Column(name = "fee_statement_lines")
	private List<SettlementFeeLine> feeStatementLines;

	public void snapshotCount(long count) {
		calculationCount = count;
	}

	@Enumerated(EnumType.STRING)
	@Column(name = "status", nullable = false, length = 20)
	private SettlementStatus status;

	@Column(name = "transferred_at")
	private LocalDateTime transferredAt;

	/** 현재 지급 시도(payout_items)의 ID. */
	private UUID transferOperationId;

	public Settlement(
		UUID sellerId,
		String settlementMonth,
		BigDecimal originalAmount,
		BigDecimal feeAmount,
		BigDecimal feeRate,
		BigDecimal settlementAmount,
		SettlementStatus status
	) {
		validateSellerId(sellerId);
		validateSettlementMonth(settlementMonth);
		validateAmount(originalAmount, "정산 원금");
		validateAmount(feeAmount, "수수료");
		validateAmount(feeRate, "수수료율");
		validateAmount(settlementAmount, "최종 정산금");
		validateStatus(status);

		this.sellerId = sellerId;
		this.settlementMonth = settlementMonth;
		this.originalAmount = originalAmount;
		this.feeAmount = feeAmount;
		this.feeRate = feeRate;
		this.settlementAmount = settlementAmount;
		this.status = status;
	}

	public static Settlement createCalculated(
		UUID sellerId,
		String settlementMonth,
		BigDecimal originalAmount,
		BigDecimal feeAmount,
		BigDecimal feeRate,
		BigDecimal settlementAmount
	) {
		return new Settlement(
			sellerId,
			settlementMonth,
			originalAmount,
			feeAmount,
			feeRate,
			settlementAmount,
			SettlementStatus.CREATED
		);
	}

	public static Settlement prepare(UUID sellerId, String settlementMonth) {
		Settlement settlement = new Settlement(
			sellerId,
			settlementMonth,
			BigDecimal.ZERO,
			BigDecimal.ZERO,
			BigDecimal.ZERO,
			BigDecimal.ZERO,
			SettlementStatus.PREPARING
		);
		settlement.assignId(UUID.randomUUID());
		return settlement;
	}

	public void beginTransfer(UUID operationId) {
		if (status != SettlementStatus.CREATED) {
			throw new BusinessException(SettlementErrorCode.SETTLEMENT_TRANSFER_NOT_ALLOWED);
		}
		transferOperationId = operationId;
		status = SettlementStatus.PENDING;
	}

	public void requirePayoutReview() {
		if (status == SettlementStatus.PENDING || status == SettlementStatus.UNKNOWN) {
			status = SettlementStatus.NEEDS_REVIEW;
		}
	}

	public void completeTransfer(LocalDateTime completedAt) {
		if (status == SettlementStatus.COMPLETED) {
			return;
		}
		status = SettlementStatus.COMPLETED;
		transferredAt = completedAt;
	}

	public void failTransfer() {
		if (status != SettlementStatus.COMPLETED) {
			status = SettlementStatus.FAILED;
		}
	}

	public boolean isTerminal() {
		return status.isTerminal();
	}

	public void prepareFailedRetry() {
		if (status == SettlementStatus.CREATED) {
			return;
		}
		if (status != SettlementStatus.FAILED) {
			throw new BusinessException(SettlementErrorCode.SETTLEMENT_TRANSFER_RETRY_NOT_ALLOWED);
		}
		status = SettlementStatus.CREATED;
		transferOperationId = null;
	}

	public boolean isTransferable() {
		return settlementAmount.compareTo(BigDecimal.ZERO) > 0;
	}

	private void validateSellerId(UUID sellerId) {
		if (sellerId == null) {
			throw new BusinessException(SettlementErrorCode.INVALID_SETTLEMENT, "판매자 ID는 null일 수 없습니다.");
		}
	}

	private void validateSettlementMonth(String settlementMonth) {
		if (settlementMonth == null || settlementMonth.isBlank()) {
			throw new BusinessException(SettlementErrorCode.INVALID_SETTLEMENT, "정산월은 비어 있을 수 없습니다.");
		}
	}

	private void validateAmount(BigDecimal amount, String fieldName) {
		if (amount == null) {
			throw new BusinessException(SettlementErrorCode.INVALID_SETTLEMENT, fieldName + "은 null일 수 없습니다.");
		}
	}

	private void validateStatus(SettlementStatus status) {
		if (status == null) {
			throw new BusinessException(SettlementErrorCode.INVALID_SETTLEMENT_STATUS);
		}
	}
}

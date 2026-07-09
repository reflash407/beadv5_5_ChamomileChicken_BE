package jabaclass.settlement.domain.model.settlement;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.UUID;

import jabaclass.settlement.common.error.BusinessException;
import jabaclass.settlement.common.error.SettlementErrorCode;
import jabaclass.settlement.domain.model.BaseEntity;
import jabaclass.settlement.domain.model.grade.SellerGrade;
import jabaclass.settlement.domain.model.grade.SellerGradePolicy;
import jabaclass.settlement.domain.model.promotion.SettlementPromotion;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

@Getter
@Entity
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@Table(
	name = "settlement_target_calculations",
	indexes = {
		@Index(
			name = "idx_stc_month_seller_fee_rate",
			columnList = "settlement_month, seller_id, applied_fee_rate"),
		@Index(name = "idx_stc_settlement_id", columnList = "settlement_id")
	})
public class SettlementTargetCalculation extends BaseEntity {

	@Column(name = "settlement_target_id", nullable = false, unique = true)
	private UUID settlementTargetId;

	@Column(name = "settlement_month", nullable = false, length = 7)
	private String settlementMonth;

	@Column(name = "seller_id", nullable = false)
	private UUID sellerId;

	@Column(name = "settlement_base_amount", nullable = false, precision = 19, scale = 2)
	private BigDecimal settlementBaseAmount;

	@Column(name = "applied_promotion_id")
	private UUID appliedPromotionId;

	@Column(name = "applied_promotion_type", length = 50)
	private String appliedPromotionType;

	@Column(name = "applied_fee_rate", precision = 10, scale = 6)
	private BigDecimal appliedFeeRate;

	@Column(name = "original_payment_target_calculation_id")
	private UUID originalPaymentTargetCalculationId;

	private UUID sellerGradeId;
	private UUID gradePolicyId;

	@Column(precision = 10, scale = 6)
	private BigDecimal baseFeeRate;

	@Column(precision = 10, scale = 6)
	private BigDecimal promotionDiscountRate;

	@Column(precision = 19, scale = 2)
	private BigDecimal feeAmount;

	@Column(precision = 19, scale = 2)
	private BigDecimal netAmount;

	@Column(name = "calculation_run_id")
	private UUID calculationRunId;

	/** 실제 포함된 정산 ID. NULL은 전환 전 미연결 계산을 나타낸다. */
	@Column(name = "settlement_id")
	private UUID settlementId;

	/** 정산 연결 UTC 시각. 새 계산은 최초 저장 시 반영한다. */
	@Column(name = "aggregated_at")
	private LocalDateTime aggregatedAt;

	@Column(name = "calculated_at", nullable = false)
	private LocalDateTime calculatedAt;

	public void linkToSettlement(UUID settlementId) {
		if (settlementId == null || this.settlementId != null) {
			throw new BusinessException(SettlementErrorCode.INVALID_SETTLEMENT, "targetId=" + settlementTargetId);
		}
		this.settlementId = settlementId;
		this.aggregatedAt = calculatedAt;
	}

	private SettlementTargetCalculation(
		UUID settlementTargetId,
		String settlementMonth,
		UUID sellerId,
		BigDecimal settlementBaseAmount,
		UUID appliedPromotionId,
		String appliedPromotionType,
		BigDecimal appliedFeeRate
	) {
		this.settlementTargetId = settlementTargetId;
		this.settlementMonth = settlementMonth;
		this.sellerId = sellerId;
		this.settlementBaseAmount = settlementBaseAmount;
		this.appliedPromotionId = appliedPromotionId;
		this.appliedPromotionType = appliedPromotionType;
		this.appliedFeeRate = appliedFeeRate;
	}

	public static SettlementTargetCalculation forPayment(
		UUID settlementTargetId,
		String settlementMonth,
		UUID sellerId,
		BigDecimal settlementBaseAmount,
		UUID appliedPromotionId,
		String appliedPromotionType,
		BigDecimal appliedFeeRate
	) {
		SettlementTargetCalculation calculation = new SettlementTargetCalculation(
			settlementTargetId,
			settlementMonth,
			sellerId,
			settlementBaseAmount,
			appliedPromotionId,
			appliedPromotionType,
			appliedFeeRate
		);
		calculation.calculatedAt = LocalDateTime.now();
		return calculation;
	}

	public static SettlementTargetCalculation calculatedPayment(
		UUID targetId,
		String month,
		UUID sellerId,
		BigDecimal amount,
		SellerGrade grade,
		SellerGradePolicy policy,
		SettlementPromotion promotion,
		BigDecimal rate,
		BigDecimal fee
	) {
		UUID promotionId = promotion == null ? null : promotion.getId();
		String promotionType = promotion == null ? null : promotion.getPromotionType().name();
		SettlementTargetCalculation calculation = new SettlementTargetCalculation(
			targetId,
			month,
			sellerId,
			amount,
			promotionId,
			promotionType,
			rate
		);
		calculation.sellerGradeId = grade.getId();
		calculation.gradePolicyId = policy.getId();
		calculation.baseFeeRate = policy.getFeeRate();
		calculation.promotionDiscountRate = policy.getFeeRate().subtract(rate);
		calculation.complete(fee);
		return calculation;
	}

	public static SettlementTargetCalculation calculatedRefund(
		UUID targetId,
		String month,
		UUID sellerId,
		BigDecimal amount,
		SettlementTargetCalculation original,
		BigDecimal fee
	) {
		SettlementTargetCalculation calculation = new SettlementTargetCalculation(
			targetId,
			month,
			sellerId,
			amount,
			original.getAppliedPromotionId(),
			original.getAppliedPromotionType(),
			original.getAppliedFeeRate()
		);
		calculation.sellerGradeId = original.getSellerGradeId();
		calculation.gradePolicyId = original.getGradePolicyId();
		calculation.baseFeeRate = original.getBaseFeeRate();
		calculation.promotionDiscountRate = original.getPromotionDiscountRate();
		calculation.originalPaymentTargetCalculationId = original.getId();
		calculation.complete(fee);
		return calculation;
	}

	private void complete(BigDecimal fee) {
		assignId(UUID.randomUUID());
		feeAmount = fee;
		netAmount = settlementBaseAmount.subtract(fee);
		calculatedAt = LocalDateTime.now(ZoneOffset.UTC);
	}

}

package jabaclass.settlement.domain.model.promotion;

import java.math.BigDecimal;

import jabaclass.settlement.common.error.BusinessException;
import jabaclass.settlement.common.error.SettlementErrorCode;
import jabaclass.settlement.domain.model.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

@Getter
@Entity
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@Table(name = "settlement_promotions")
public class SettlementPromotion extends BaseEntity {

	public enum ApplicationType {
		FIXED_RATE,
		RATE_DISCOUNT
	}

	@Enumerated(EnumType.STRING)
	@Column(name = "application_type", nullable = false)
	private ApplicationType applicationType = ApplicationType.FIXED_RATE;

	public BigDecimal apply(BigDecimal baseRate) {
		return applicationType == ApplicationType.RATE_DISCOUNT
			? baseRate.subtract(feeRate).max(BigDecimal.ZERO)
			: feeRate;
	}

	@Column(name = "name", nullable = false, length = 100)
	private String name;

	@Enumerated(EnumType.STRING)
	@Column(name = "promotion_type", nullable = false, length = 30)
	private PromotionType promotionType;

	@Column(name = "fee_rate", nullable = false, precision = 10, scale = 6)
	private BigDecimal feeRate;

	@Column(name = "duration_days", nullable = false)
	private Integer durationDays;

	@Column(name = "active", nullable = false)
	private boolean active;

	public SettlementPromotion(
		String name,
		PromotionType promotionType,
		BigDecimal feeRate,
		Integer durationDays,
		boolean active
	) {
		validateName(name);
		validatePromotionType(promotionType);
		validateFeeRate(feeRate);
		validateDurationDays(durationDays);

		this.name = name;
		this.promotionType = promotionType;
		this.feeRate = feeRate;
		this.durationDays = durationDays;
		this.active = active;
	}

	private void validateName(String name) {
		if (name == null || name.isBlank()) {
			throw new BusinessException(SettlementErrorCode.INVALID_SETTLEMENT_PROMOTION, "프로모션명은 비어 있을 수 없습니다.");
		}
	}

	private void validatePromotionType(PromotionType promotionType) {
		if (promotionType == null) {
			throw new BusinessException(SettlementErrorCode.INVALID_SETTLEMENT_PROMOTION, "프로모션 타입은 비어 있을 수 없습니다.");
		}
	}

	private void validateFeeRate(BigDecimal feeRate) {
		if (feeRate == null) {
			throw new BusinessException(SettlementErrorCode.INVALID_SETTLEMENT_PROMOTION, "프로모션 수수료율은 null일 수 없습니다.");
		}
	}

	private void validateDurationDays(Integer durationDays) {
		if (durationDays == null || durationDays <= 0) {
			throw new BusinessException(SettlementErrorCode.INVALID_SETTLEMENT_PROMOTION, "프로모션 기간 일수는 1 이상이어야 합니다.");
		}
	}
}

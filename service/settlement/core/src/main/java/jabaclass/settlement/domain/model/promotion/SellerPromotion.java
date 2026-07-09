package jabaclass.settlement.domain.model.promotion;

import java.time.LocalDateTime;
import java.util.UUID;

import jabaclass.settlement.common.error.BusinessException;
import jabaclass.settlement.common.error.SettlementErrorCode;
import jabaclass.settlement.domain.model.BaseEntity;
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
	name = "seller_promotions",
	indexes = {
		@Index(
			name = "idx_seller_promotions_seller_period",
			columnList = "seller_id, started_at, ended_at"
		)
	}
)
public class SellerPromotion extends BaseEntity {

	@Column(name = "seller_id", nullable = false)
	private UUID sellerId;

	@Column(name = "promotion_id", nullable = false)
	private UUID promotionId;

	@Column(name = "started_at", nullable = false)
	private LocalDateTime startedAt;

	@Column(name = "ended_at")
	private LocalDateTime endedAt;

	@Column(name = "active", nullable = false)
	private boolean active;

	private SellerPromotion(
		UUID sellerId,
		UUID promotionId,
		LocalDateTime startedAt,
		LocalDateTime endedAt,
		boolean active
	) {
		validateRequiredId(sellerId, "판매자 ID");
		validateRequiredId(promotionId, "프로모션 ID");
		validateStartedAt(startedAt);

		this.sellerId = sellerId;
		this.promotionId = promotionId;
		this.startedAt = startedAt;
		this.endedAt = endedAt;
		this.active = active;
	}

	public static SellerPromotion assign(
		UUID sellerId,
		SettlementPromotion promotion,
		LocalDateTime startedAt
	) {
		validatePromotion(promotion);
		validateStaticStartedAt(startedAt);

		return new SellerPromotion(
			sellerId,
			promotion.getId(),
			startedAt,
			startedAt.plusDays(promotion.getDurationDays()).minusNanos(1),
			true
		);
	}

	private void validateRequiredId(UUID id, String fieldName) {
		if (id == null) {
			throw new BusinessException(SettlementErrorCode.INVALID_SETTLEMENT_PROMOTION, fieldName + "는 null일 수 없습니다.");
		}
	}

	private void validateStartedAt(LocalDateTime startedAt) {
		if (startedAt == null) {
			throw new BusinessException(SettlementErrorCode.INVALID_SETTLEMENT_PROMOTION, "프로모션 시작일은 null일 수 없습니다.");
		}
	}

	private static void validatePromotion(SettlementPromotion promotion) {
		if (promotion == null) {
			throw new BusinessException(SettlementErrorCode.INVALID_SETTLEMENT_PROMOTION, "프로모션 정보는 null일 수 없습니다.");
		}
		if (promotion.getId() == null) {
			throw new BusinessException(SettlementErrorCode.INVALID_SETTLEMENT_PROMOTION, "프로모션 ID는 null일 수 없습니다.");
		}
	}

	private static void validateStaticStartedAt(LocalDateTime startedAt) {
		if (startedAt == null) {
			throw new BusinessException(SettlementErrorCode.INVALID_SETTLEMENT_PROMOTION, "프로모션 시작일은 null일 수 없습니다.");
		}
	}
}

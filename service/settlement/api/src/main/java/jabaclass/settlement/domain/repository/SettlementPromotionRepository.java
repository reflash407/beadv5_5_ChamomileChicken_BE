package jabaclass.settlement.domain.repository;

import java.util.Optional;

import jabaclass.settlement.domain.model.promotion.PromotionType;
import jabaclass.settlement.domain.model.promotion.SettlementPromotion;

public interface SettlementPromotionRepository {

	Optional<SettlementPromotion> findActiveByPromotionType(PromotionType promotionType);
}

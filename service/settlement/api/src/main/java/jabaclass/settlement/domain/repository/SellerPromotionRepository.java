package jabaclass.settlement.domain.repository;

import java.time.LocalDateTime;
import java.util.UUID;

import jabaclass.settlement.domain.model.promotion.SellerPromotion;

public interface SellerPromotionRepository {

	boolean existsBySellerIdAndPromotionIdAndStartedAt(UUID sellerId, UUID promotionId, LocalDateTime startedAt);

	SellerPromotion save(SellerPromotion sellerPromotion);
}

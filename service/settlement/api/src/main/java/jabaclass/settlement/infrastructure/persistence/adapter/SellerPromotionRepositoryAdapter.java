package jabaclass.settlement.infrastructure.persistence.adapter;

import java.time.LocalDateTime;
import java.util.UUID;

import org.springframework.stereotype.Repository;

import jabaclass.settlement.domain.model.promotion.SellerPromotion;
import jabaclass.settlement.domain.repository.SellerPromotionRepository;
import jabaclass.settlement.infrastructure.persistence.SellerPromotionJpaRepository;
import lombok.RequiredArgsConstructor;

@Repository
@RequiredArgsConstructor
public class SellerPromotionRepositoryAdapter implements SellerPromotionRepository {

	private final SellerPromotionJpaRepository sellerPromotionJpaRepository;

	@Override
	public boolean existsBySellerIdAndPromotionIdAndStartedAt(
		UUID sellerId,
		UUID promotionId,
		LocalDateTime startedAt
	) {
		return sellerPromotionJpaRepository.existsBySellerIdAndPromotionIdAndStartedAt(
			sellerId,
			promotionId,
			startedAt
		);
	}

	@Override
	public SellerPromotion save(SellerPromotion sellerPromotion) {
		return sellerPromotionJpaRepository.save(sellerPromotion);
	}
}

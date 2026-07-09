package jabaclass.settlement.infrastructure.persistence;

import java.util.Optional;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;

import jabaclass.settlement.domain.model.promotion.PromotionType;
import jabaclass.settlement.domain.model.promotion.SettlementPromotion;

public interface SettlementPromotionJpaRepository extends JpaRepository<SettlementPromotion, UUID> {

	Optional<SettlementPromotion> findFirstByPromotionTypeAndActiveTrue(PromotionType promotionType);
}

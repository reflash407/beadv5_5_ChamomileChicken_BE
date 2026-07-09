package jabaclass.settlement.infrastructure.persistence;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import jabaclass.settlement.domain.model.promotion.SellerPromotion;

public interface SellerPromotionJpaRepository extends JpaRepository<SellerPromotion, UUID> {

	List<SellerPromotion> findBySellerId(UUID sellerId);

	boolean existsBySellerIdAndPromotionIdAndStartedAt(UUID sellerId, UUID promotionId, LocalDateTime startedAt);

	@Query("""
		SELECT promotion
		FROM SellerPromotion promotion
		WHERE promotion.sellerId IN :sellerIds
			AND promotion.startedAt <= :until
			AND (promotion.endedAt IS NULL OR promotion.endedAt >= :from)
		""")
	List<SellerPromotion> findAllOverlapping(
		@Param("sellerIds") Set<UUID> sellerIds,
		@Param("from") LocalDateTime from,
		@Param("until") LocalDateTime until
	);
}

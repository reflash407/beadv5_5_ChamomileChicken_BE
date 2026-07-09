package jabaclass.settlement.domain.repository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import jabaclass.settlement.application.dto.calculation.OriginalPaymentCalculation;
import jabaclass.settlement.domain.model.grade.SellerGrade;
import jabaclass.settlement.domain.model.grade.SellerGradePolicy;
import jabaclass.settlement.domain.model.grade.SellerProfile;
import jabaclass.settlement.domain.model.promotion.SellerPromotion;
import jabaclass.settlement.domain.model.promotion.SettlementPromotion;
import jabaclass.settlement.domain.model.settlement.SettlementTargetCalculation;

public interface SettlementCalculationQueryRepository {

	Map<UUID, SellerProfile> findSellerProfiles(Set<UUID> sellerIds);

	List<SellerGrade> findGrades(Set<UUID> sellerIds, Set<String> months);

	Map<UUID, SellerGradePolicy> findGradePolicies(Set<UUID> policyIds);

	List<SellerPromotion> findPromotionAssignments(
		Set<UUID> sellerIds,
		LocalDateTime from,
		LocalDateTime until
	);

	Map<UUID, SettlementPromotion> findPromotions(Set<UUID> promotionIds);

	Map<UUID, SettlementTargetCalculation> findExistingCalculations(Set<UUID> targetIds);

	Map<UUID, OriginalPaymentCalculation> findOriginalPayments(Set<UUID> paymentIds);
}

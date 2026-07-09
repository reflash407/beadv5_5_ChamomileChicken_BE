package jabaclass.settlement.infrastructure.persistence.adapter;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.springframework.stereotype.Repository;

import jabaclass.settlement.common.error.BusinessException;
import jabaclass.settlement.application.exception.SettlementBatchErrorCode;
import jabaclass.settlement.application.dto.calculation.OriginalPaymentCalculation;
import jabaclass.settlement.domain.model.grade.SellerGrade;
import jabaclass.settlement.domain.model.grade.SellerGradePolicy;
import jabaclass.settlement.domain.model.grade.SellerProfile;
import jabaclass.settlement.domain.model.promotion.SellerPromotion;
import jabaclass.settlement.domain.model.promotion.SettlementPromotion;
import jabaclass.settlement.domain.model.settlement.SettlementTargetCalculation;
import jabaclass.settlement.domain.model.settlement.SettlementTargetType;
import jabaclass.settlement.domain.repository.SettlementCalculationQueryRepository;
import jabaclass.settlement.infrastructure.persistence.SellerGradeJpaRepository;
import jabaclass.settlement.infrastructure.persistence.SellerGradePolicyJpaRepository;
import jabaclass.settlement.infrastructure.persistence.SellerProfileJpaRepository;
import jabaclass.settlement.infrastructure.persistence.SellerPromotionJpaRepository;
import jabaclass.settlement.infrastructure.persistence.SettlementCalculationQueryJpaRepository;
import jabaclass.settlement.infrastructure.persistence.SettlementPromotionJpaRepository;
import jabaclass.settlement.infrastructure.persistence.SettlementTargetCalculationJpaRepository;
import lombok.RequiredArgsConstructor;

@Repository
@RequiredArgsConstructor
public class SettlementCalculationQueryRepositoryAdapter implements SettlementCalculationQueryRepository {

	private final SettlementCalculationQueryJpaRepository calculationQueryJpaRepository;
	private final SettlementTargetCalculationJpaRepository targetCalculationJpaRepository;
	private final SellerProfileJpaRepository sellerProfileJpaRepository;
	private final SellerGradeJpaRepository sellerGradeJpaRepository;
	private final SellerGradePolicyJpaRepository sellerGradePolicyJpaRepository;
	private final SellerPromotionJpaRepository sellerPromotionJpaRepository;
	private final SettlementPromotionJpaRepository settlementPromotionJpaRepository;

	@Override
	public Map<UUID, SellerProfile> findSellerProfiles(Set<UUID> sellerIds) {
		return sellerProfileJpaRepository.findAllById(sellerIds)
			.stream()
			.collect(Collectors.toMap(SellerProfile::getSellerId, Function.identity()));
	}

	@Override
	public List<SellerGrade> findGrades(Set<UUID> sellerIds, Set<String> months) {
		return sellerGradeJpaRepository.findAllBySellerIdInAndCalculatedMonthIn(sellerIds, months);
	}

	@Override
	public Map<UUID, SellerGradePolicy> findGradePolicies(Set<UUID> policyIds) {
		if (policyIds.isEmpty()) {
			return Map.of();
		}

		return sellerGradePolicyJpaRepository.findAllById(policyIds)
			.stream()
			.collect(Collectors.toMap(SellerGradePolicy::getId, Function.identity()));
	}

	@Override
	public List<SellerPromotion> findPromotionAssignments(
		Set<UUID> sellerIds,
		LocalDateTime from,
		LocalDateTime until
	) {
		return sellerPromotionJpaRepository.findAllOverlapping(sellerIds, from, until);
	}

	@Override
	public Map<UUID, SettlementPromotion> findPromotions(Set<UUID> promotionIds) {
		if (promotionIds.isEmpty()) {
			return Map.of();
		}

		return settlementPromotionJpaRepository.findAllById(promotionIds)
			.stream()
			.collect(Collectors.toMap(SettlementPromotion::getId, Function.identity()));
	}

	@Override
	public Map<UUID, SettlementTargetCalculation> findExistingCalculations(Set<UUID> targetIds) {
		return targetCalculationJpaRepository.findAllBySettlementTargetIdIn(targetIds)
			.stream()
			.collect(Collectors.toMap(
				SettlementTargetCalculation::getSettlementTargetId,
				Function.identity()
			));
	}

	@Override
	public Map<UUID, OriginalPaymentCalculation> findOriginalPayments(Set<UUID> paymentIds) {
		if (paymentIds.isEmpty()) {
			return Map.of();
		}

		return calculationQueryJpaRepository.findOriginalPayments(SettlementTargetType.PAYMENT, paymentIds)
			.stream()
			.collect(Collectors.toMap(
				OriginalPaymentCalculation::paymentId,
				Function.identity(),
				(first, duplicate) -> {
					throw new BusinessException(SettlementBatchErrorCode.ORIGINAL_PAYMENT_CALCULATION_DUPLICATE);
				}
			));
	}
}

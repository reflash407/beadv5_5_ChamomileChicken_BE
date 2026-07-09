package jabaclass.settlement.application.service.calculation;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.springframework.stereotype.Service;

import jabaclass.settlement.application.dto.AppliedPromotion;
import jabaclass.settlement.application.dto.calculation.SettlementCalculationInput;
import jabaclass.settlement.application.dto.calculation.SettlementPaymentPolicy;
import jabaclass.settlement.application.dto.calculation.SettlementPaymentPolicySelection;
import jabaclass.settlement.application.exception.SettlementCalculationErrorCode;
import jabaclass.settlement.application.exception.SettlementCalculationHoldException;
import jabaclass.settlement.application.service.promotion.SellerPromotionPolicyService;
import jabaclass.settlement.domain.model.grade.SellerGrade;
import jabaclass.settlement.domain.model.grade.SellerGradePolicy;
import jabaclass.settlement.domain.model.grade.SellerProfile;
import jabaclass.settlement.domain.model.promotion.SellerPromotion;
import jabaclass.settlement.domain.model.promotion.SettlementPromotion;
import jabaclass.settlement.domain.repository.SettlementCalculationQueryRepository;
import lombok.RequiredArgsConstructor;

@Service
@RequiredArgsConstructor
public class SettlementPaymentPolicyService {

	private final SettlementCalculationQueryRepository calculationQueryRepository;
	private final SellerPromotionPolicyService sellerPromotionPolicyService;

	public SettlementPaymentPolicySelection selectPolicies(List<? extends SettlementCalculationInput> payments) {
		if (payments.isEmpty()) {
			return new SettlementPaymentPolicySelection(Map.of(), Map.of());
		}

		Set<UUID> sellerIds = payments.stream()
			.map(SettlementCalculationInput::sellerId)
			.collect(Collectors.toSet());

		Map<UUID, SellerProfile> profiles = calculationQueryRepository.findSellerProfiles(sellerIds);
		Set<String> gradeMonths = payments.stream()
			.map(payment -> payment.businessMonth().toString())
			.collect(Collectors.toSet());
		Map<UUID, Map<String, SellerGrade>> grades = calculationQueryRepository.findGrades(sellerIds, gradeMonths)
			.stream()
			.collect(Collectors.groupingBy(
				SellerGrade::getSellerId,
				Collectors.toMap(SellerGrade::getCalculatedMonth, Function.identity())
			));
		Map<UUID, List<SellerPromotion>> assignments = findPromotionAssignments(payments, sellerIds);
		Set<UUID> promotionIds = assignments.values().stream()
			.flatMap(List::stream)
			.map(SellerPromotion::getPromotionId)
			.collect(Collectors.toSet());
		Map<UUID, SettlementPromotion> promotions = calculationQueryRepository.findPromotions(promotionIds);

		return selectPaymentPolicies(
			payments,
			profiles,
			grades,
			assignments,
			promotions
		);
	}

	private SettlementPaymentPolicySelection selectPaymentPolicies(
		List<? extends SettlementCalculationInput> payments,
		Map<UUID, SellerProfile> profiles,
		Map<UUID, Map<String, SellerGrade>> grades,
		Map<UUID, List<SellerPromotion>> assignments,
		Map<UUID, SettlementPromotion> promotions
	) {
		Set<UUID> policyIds = grades.values().stream()
			.flatMap(monthlyGrades -> monthlyGrades.values().stream())
			.map(SellerGrade::getSellerGradePolicyId)
			.collect(Collectors.toSet());
		Map<UUID, SellerGradePolicy> gradePolicies = calculationQueryRepository.findGradePolicies(policyIds);
		Map<UUID, SettlementPaymentPolicy> selected = new HashMap<>();
		Map<UUID, String> holds = new HashMap<>();

		for (SettlementCalculationInput payment : payments) {
			try {
				SellerProfile profile = requireApprovedSeller(payment, profiles.get(payment.sellerId()));
				String month = payment.businessMonth().toString();
				SellerGrade grade = grades.getOrDefault(payment.sellerId(), Map.of()).get(month);
				if (grade == null) {
					throw new SettlementCalculationHoldException(SettlementCalculationErrorCode.MONTHLY_GRADE_MISSING, month);
				}
				SellerGradePolicy gradePolicy = gradePolicies.get(grade.getSellerGradePolicyId());

				SettlementPaymentPolicy policy = selectPaymentPolicy(
					payment,
					profile,
					grade,
					gradePolicy,
					assignments.getOrDefault(payment.sellerId(), List.of()),
					promotions
				);
				selected.put(payment.id(), policy);
			} catch (SettlementCalculationHoldException hold) {
				holds.put(payment.id(), hold.getMessage());
			}
		}

		return new SettlementPaymentPolicySelection(selected, holds);
	}

	private Map<UUID, List<SellerPromotion>> findPromotionAssignments(
		List<? extends SettlementCalculationInput> payments,
		Set<UUID> sellerIds
	) {
		LocalDateTime from = payments.stream()
			.map(SettlementCalculationInput::occurredAt)
			.min(LocalDateTime::compareTo)
			.orElseThrow();
		LocalDateTime until = payments.stream()
			.map(SettlementCalculationInput::occurredAt)
			.max(LocalDateTime::compareTo)
			.orElseThrow();

		return calculationQueryRepository.findPromotionAssignments(sellerIds, from, until)
			.stream()
			.collect(Collectors.groupingBy(SellerPromotion::getSellerId));
	}

	private SellerProfile requireApprovedSeller(SettlementCalculationInput payment, SellerProfile profile) {
		if (profile == null) {
			throw new SettlementCalculationHoldException(SettlementCalculationErrorCode.SELLER_PROFILE_MISSING);
		}

		if (payment.occurredAt().isBefore(profile.getRegisteredAt())) {
			throw new SettlementCalculationHoldException(SettlementCalculationErrorCode.PAYMENT_BEFORE_SELLER_APPROVAL);
		}

		return profile;
	}

	private SettlementPaymentPolicy selectPaymentPolicy(
		SettlementCalculationInput payment,
		SellerProfile profile,
		SellerGrade grade,
		SellerGradePolicy gradePolicy,
		List<SellerPromotion> assignments,
		Map<UUID, SettlementPromotion> promotions
	) {
		if (gradePolicy == null) {
			throw new SettlementCalculationHoldException(SettlementCalculationErrorCode.GRADE_POLICY_MISSING);
		}

		BigDecimal baseRate = gradePolicy.getFeeRate();
		validateRate(baseRate, SettlementCalculationErrorCode.BASE_FEE_RATE_INVALID);

		AppliedPromotion promotion = sellerPromotionPolicyService.applyHistorical(
			payment.occurredAt(),
			profile.getRegisteredAt(),
			baseRate,
			assignments,
			promotions
		);
		validateRate(promotion.feeRate(), SettlementCalculationErrorCode.APPLIED_FEE_RATE_INVALID);

		return new SettlementPaymentPolicy(
			grade,
			gradePolicy,
			promotion.promotion(),
			promotion.feeRate()
		);
	}

	private void validateRate(BigDecimal rate, SettlementCalculationErrorCode errorCode) {
		if (rate.signum() < 0 || rate.compareTo(BigDecimal.ONE) > 0) {
			throw new SettlementCalculationHoldException(errorCode);
		}
	}
}

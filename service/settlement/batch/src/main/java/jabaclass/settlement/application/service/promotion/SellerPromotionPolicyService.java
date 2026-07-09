package jabaclass.settlement.application.service.promotion;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.stereotype.Service;

import jabaclass.settlement.application.dto.AppliedPromotion;
import jabaclass.settlement.application.exception.SettlementCalculationErrorCode;
import jabaclass.settlement.application.exception.SettlementCalculationHoldException;
import jabaclass.settlement.domain.model.promotion.SellerPromotion;
import jabaclass.settlement.domain.model.promotion.SettlementPromotion;

@Service
public class SellerPromotionPolicyService {

	/** 결제 당시 할당된 우대 이력으로 수수료율을 결정한다. */
	public AppliedPromotion applyHistorical(
		LocalDateTime occurredAt,
		LocalDateTime registeredAt,
		BigDecimal baseRate,
		List<SellerPromotion> assignments,
		Map<UUID, SettlementPromotion> policies
	) {
		if (!occurredAt.isBefore(registeredAt.plusDays(30))) {
			return new AppliedPromotion(null, baseRate);
		}

		SellerPromotion assignment = assignments.stream()
			.filter(candidate -> !candidate.getStartedAt().isAfter(occurredAt))
			.filter(candidate -> candidate.getEndedAt() == null
				|| !candidate.getEndedAt().isBefore(occurredAt))
			.max(Comparator.comparing(SellerPromotion::getStartedAt))
			.orElseThrow(() -> new SettlementCalculationHoldException(SettlementCalculationErrorCode.PROMOTION_ASSIGNMENT_MISSING));

		SettlementPromotion policy = policies.get(assignment.getPromotionId());
		if (policy == null) {
			throw new SettlementCalculationHoldException(SettlementCalculationErrorCode.PROMOTION_POLICY_MISSING);
		}

		return new AppliedPromotion(policy, policy.apply(baseRate));
	}
}

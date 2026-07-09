package jabaclass.settlement.application.dto.calculation;

import java.math.BigDecimal;

import jabaclass.settlement.domain.model.grade.SellerGrade;
import jabaclass.settlement.domain.model.grade.SellerGradePolicy;
import jabaclass.settlement.domain.model.promotion.SettlementPromotion;

public record SettlementPaymentPolicy(
	SellerGrade grade,
	SellerGradePolicy base,
	SettlementPromotion promotion,
	BigDecimal rate
) {
}

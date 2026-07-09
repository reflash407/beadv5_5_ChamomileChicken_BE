package jabaclass.settlement.application.dto;

import java.math.BigDecimal;

import jabaclass.settlement.domain.model.promotion.SettlementPromotion;

public record AppliedPromotion(
	SettlementPromotion promotion,
	BigDecimal feeRate
) {
}

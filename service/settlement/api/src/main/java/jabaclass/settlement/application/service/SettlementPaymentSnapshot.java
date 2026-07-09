package jabaclass.settlement.application.service;

import java.math.BigDecimal;
import java.util.Objects;

import jabaclass.settlement.application.dto.SettlementPaymentSource;
import jabaclass.settlement.common.error.BusinessException;
import jabaclass.settlement.common.error.SettlementErrorCode;
import jabaclass.settlement.domain.model.settlement.SettlementTarget;

record SettlementPaymentSnapshot(
	BigDecimal original, BigDecimal sellerDiscount, BigDecimal platformDiscount, int quantity
) {

	static SettlementPaymentSnapshot from(SettlementPaymentSource source) {
		BigDecimal original = source.originalAmount() == null ? source.settlementBaseAmount() : source.originalAmount();
		return new SettlementPaymentSnapshot(original, discount(source.sellerDiscountAmount()),
			discount(source.platformDiscountAmount()), source.quantity());
	}

	void validate(BigDecimal settlementBase) {
		if (settlementBase == null || settlementBase.signum() < 0) {
			throw new BusinessException(SettlementErrorCode.INVALID_SETTLEMENT_AMOUNT, "판매자 매출 금액 불일치");
		}
		if (sellerDiscount.signum() < 0 || platformDiscount.signum() < 0
			|| original.subtract(sellerDiscount).compareTo(settlementBase) != 0
			|| settlementBase.subtract(platformDiscount).signum() < 0) {
			throw new BusinessException(SettlementErrorCode.INVALID_SETTLEMENT_AMOUNT, "매출 할인 스냅샷 불일치");
		}
	}

	void requireSameAs(SettlementTarget previous) {
		if (previous.getOriginalAmount() == null) {
			return;
		}
		if (original == null || previous.getOriginalAmount().compareTo(original) != 0
			|| discount(previous.getSellerDiscountAmount()).compareTo(sellerDiscount) != 0
			|| discount(previous.getPlatformDiscountAmount()).compareTo(platformDiscount) != 0
			|| (previous.getQuantity() > 0 && previous.getQuantity() != quantity)) {
			throw new BusinessException(SettlementErrorCode.SETTLEMENT_SOURCE_CONFLICT, "매출 할인 스냅샷 불일치");
		}
	}

	private static BigDecimal discount(BigDecimal amount) {
		return Objects.requireNonNullElse(amount, BigDecimal.ZERO);
	}
}

package jabaclass.order.presentation.dto.response;

import java.math.BigDecimal;

public record CheckoutQuoteResponseDto(
	BigDecimal unitPrice,
	BigDecimal originalAmount,
	BigDecimal sellerDiscountAmount,
	BigDecimal platformDiscountAmount,
	BigDecimal customerPayableAmount,
	BigDecimal maxUsableDeposit,
	BigDecimal depositAmount,
	BigDecimal pgAmount,
	BigDecimal totalAmount,
	BigDecimal roundingAdjustmentAmount
) {
}

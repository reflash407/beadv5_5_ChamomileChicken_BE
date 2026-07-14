package jabaclass.product.presentation.dto.response;

import java.math.BigDecimal;
import java.util.UUID;

import jabaclass.product.domain.model.ProductPriceQuote;

public record ProductPriceQuoteResponseDto(
	BigDecimal unitPrice,
	BigDecimal originalAmount,
	BigDecimal sellerDiscountAmount,
	BigDecimal platformDiscountAmount,
	BigDecimal sellerGrossAmount,
	BigDecimal customerPayableAmount,
	UUID sellerPolicyId,
	UUID platformPolicyId) {
	public static ProductPriceQuoteResponseDto from(ProductPriceQuote q) {
		return new ProductPriceQuoteResponseDto(
			q.unitPrice(),
			q.originalAmount(),
			q.sellerDiscountAmount(),
			q.platformDiscountAmount(),
			q.sellerGrossAmount(),
			q.customerPayableAmount(),
			q.sellerPolicyId(),
			q.platformPolicyId()
		);
	}
}

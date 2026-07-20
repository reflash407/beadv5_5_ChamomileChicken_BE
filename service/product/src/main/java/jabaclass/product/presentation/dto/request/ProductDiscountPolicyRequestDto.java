package jabaclass.product.presentation.dto.request;

import java.math.BigDecimal;
import java.time.Instant;

import jabaclass.product.domain.model.ProductDiscountPolicy.DiscountType;
import jabaclass.product.domain.model.ProductDiscountPolicy.Funding;

public record ProductDiscountPolicyRequestDto(
	DiscountType discountType,
	Funding funding,
	BigDecimal discountValue,
	Instant startsAt,
	Instant endsAt) {
}

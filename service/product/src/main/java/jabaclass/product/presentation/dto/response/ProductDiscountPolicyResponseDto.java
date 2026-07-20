package jabaclass.product.presentation.dto.response;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

import jabaclass.product.domain.model.ProductDiscountPolicy;

public record ProductDiscountPolicyResponseDto(
	UUID id,
	UUID productId,
	String discountType,
	String funding,
	BigDecimal discountValue,
	Instant startsAt,
	Instant endsAt,
	boolean active) {
	public static ProductDiscountPolicyResponseDto from(ProductDiscountPolicy p) {
		return new ProductDiscountPolicyResponseDto(
			p.getId(),
			p.getProductId(),
			p.getDiscountType().name(),
			p.getFunding().name(),
			p.getDiscountValue(),
			p.getStartsAt(),
			p.getEndsAt(),
			p.isActive()
		);
	}
}

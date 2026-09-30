package jabaclass.product.application.usecase;

import java.util.UUID;

import jabaclass.product.presentation.dto.request.ProductDiscountPolicyRequestDto;
import jabaclass.product.presentation.dto.response.ProductDiscountPolicyResponseDto;

public interface ProductDiscountPolicyUseCase {
	ProductDiscountPolicyResponseDto create(
		UUID productId,
		UUID actor,
		String role,
		ProductDiscountPolicyRequestDto request
	);

	void disable(
		UUID productId,
		UUID policyId,
		UUID actor,
		String role
	);
}

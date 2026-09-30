package jabaclass.product.presentation.controller;

import java.util.UUID;

import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import jabaclass.product.common.auth.CurrentUser;
import jabaclass.product.common.auth.CurrentUserRole;
import jabaclass.product.presentation.dto.request.ProductDiscountPolicyRequestDto;
import lombok.RequiredArgsConstructor;

@RestController
@RequiredArgsConstructor
@RequestMapping("/api/v1/products/{productId}/discount-policies")
public class ProductDiscountPolicyController {

	private final jabaclass.product.application.usecase.ProductDiscountPolicyUseCase service;

	@PostMapping
	public jabaclass.product.presentation.dto.response.ProductDiscountPolicyResponseDto create(
		@PathVariable UUID productId,
		@CurrentUser UUID userId,
		@CurrentUserRole String role,
		@RequestBody ProductDiscountPolicyRequestDto q
	) {
		return service.create(
			productId,
			userId,
			role,
			q
		);
	}

	@DeleteMapping("/{policyId}")
	public void disable(
		@PathVariable UUID productId,
		@PathVariable UUID policyId,
		@CurrentUser UUID userId,
		@CurrentUserRole String role
	) {
		service.disable(
			productId,
			policyId,
			userId,
			role
		);
	}
}

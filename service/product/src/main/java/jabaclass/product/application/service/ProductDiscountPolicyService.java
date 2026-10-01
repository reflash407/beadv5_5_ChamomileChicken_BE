package jabaclass.product.application.service;

import java.util.UUID;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import jabaclass.product.common.exception.CommonErrorCode;
import jabaclass.product.common.exception.BusinessException;
import jabaclass.product.application.exception.ProductErrorCode;
import jabaclass.product.application.usecase.ProductDiscountPolicyUseCase;
import jabaclass.product.domain.model.Product;
import jabaclass.product.domain.model.ProductDiscountPolicy;
import jabaclass.product.domain.repository.ProductDiscountPolicyRepository;
import jabaclass.product.domain.repository.ProductRepository;
import jabaclass.product.presentation.dto.request.ProductDiscountPolicyRequestDto;
import jabaclass.product.presentation.dto.response.ProductDiscountPolicyResponseDto;
import lombok.RequiredArgsConstructor;

@Service
@RequiredArgsConstructor
@Transactional
public class ProductDiscountPolicyService implements ProductDiscountPolicyUseCase {

	private final ProductRepository productRepository;
	private final ProductDiscountPolicyRepository productDiscountPolicyRepository;

	@Override
	public ProductDiscountPolicyResponseDto create(
		UUID productId,
		UUID actorId,
		String role,
		ProductDiscountPolicyRequestDto request
	) {
		Product product =
			productRepository.findByIdWithLock(productId)
				.orElseThrow(() -> new BusinessException(CommonErrorCode.PRODUCT_NOT_FOUND));
		boolean admin = "ADMIN".equals(role) || "ROLE_ADMIN".equals(role);
		if ((!product.getSellerId().equals(actorId) && !admin)
			|| (request.funding() == ProductDiscountPolicy.Funding.PLATFORM && !admin)) {
			throw new BusinessException(CommonErrorCode.MATCH_FAIL);
		}

		ProductDiscountPolicy discountPolicy =
			ProductDiscountPolicy.create(
				productId,
				request.discountType(),
				request.funding(),
				request.discountValue(),
				request.startsAt(),
				request.endsAt()
			);
		for (ProductDiscountPolicy old : productDiscountPolicyRepository.findByProductIdAndActiveTrue(productId)) {
			if (old.getFunding() == discountPolicy.getFunding()
				&& old.getStartsAt().isBefore(discountPolicy.getEndsAt())
				&& discountPolicy.getStartsAt().isBefore(old.getEndsAt())) {
				throw new BusinessException(ProductErrorCode.DISCOUNT_PERIOD_CONFLICT);
			}
		}
		return ProductDiscountPolicyResponseDto.from(
			productDiscountPolicyRepository.save(discountPolicy));
	}

	@Override
	public void disable(
		UUID productId,
		UUID policyId,
		UUID actorId,
		String role
	) {
		Product product =
			productRepository.findByIdWithLock(productId)
				.orElseThrow(() -> new BusinessException(CommonErrorCode.PRODUCT_NOT_FOUND));
		ProductDiscountPolicy discountPolicy =
			productDiscountPolicyRepository.findById(policyId)
				.orElseThrow(() -> new BusinessException(ProductErrorCode.DISCOUNT_POLICY_NOT_FOUND));
		boolean admin = "ADMIN".equals(role) || "ROLE_ADMIN".equals(role);
		if (!discountPolicy.getProductId().equals(productId)
			|| (!product.getSellerId().equals(actorId) && !admin)
			|| (discountPolicy.getFunding() == ProductDiscountPolicy.Funding.PLATFORM && !admin)) {
			throw new BusinessException(CommonErrorCode.MATCH_FAIL);
		}

		discountPolicy.disable();
		productDiscountPolicyRepository.save(discountPolicy);
	}
}

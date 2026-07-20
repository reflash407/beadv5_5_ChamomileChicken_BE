package jabaclass.product.domain.repository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import jabaclass.product.domain.model.ProductDiscountPolicy;

public interface ProductDiscountPolicyRepository {
	ProductDiscountPolicy save(ProductDiscountPolicy entity);

	Optional<ProductDiscountPolicy> findById(UUID id);

	List<ProductDiscountPolicy> findByProductIdAndActiveTrue(UUID productId);
}

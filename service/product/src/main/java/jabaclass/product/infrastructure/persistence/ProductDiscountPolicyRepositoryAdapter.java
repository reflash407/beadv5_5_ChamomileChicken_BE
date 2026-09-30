package jabaclass.product.infrastructure.persistence;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.stereotype.Repository;

import jabaclass.product.domain.model.ProductDiscountPolicy;
import jabaclass.product.domain.repository.ProductDiscountPolicyRepository;
import lombok.RequiredArgsConstructor;

@Repository
@RequiredArgsConstructor
public class ProductDiscountPolicyRepositoryAdapter implements ProductDiscountPolicyRepository {

	private final ProductDiscountPolicyJpaRepository repository;

	public ProductDiscountPolicy save(ProductDiscountPolicy entity) {
		return repository.saveAndFlush(entity);
	}

	public Optional<ProductDiscountPolicy> findById(UUID id) {
		return repository.findById(id);
	}

	public List<ProductDiscountPolicy> findByProductIdAndActiveTrue(UUID productId) {
		return repository.findByProductIdAndActiveTrue(productId);
	}
}

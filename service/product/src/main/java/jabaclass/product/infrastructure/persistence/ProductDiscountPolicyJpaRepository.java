package jabaclass.product.infrastructure.persistence;

import java.util.List;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;

import jabaclass.product.domain.model.ProductDiscountPolicy;

public interface ProductDiscountPolicyJpaRepository
	extends JpaRepository<ProductDiscountPolicy, UUID> {
	List<ProductDiscountPolicy> findByProductIdAndActiveTrue(UUID productId);
}

package jabaclass.settlement.infrastructure.persistence.adapter;

import java.util.Optional;
import java.util.UUID;

import org.springframework.stereotype.Repository;

import jabaclass.settlement.domain.model.grade.SellerProfile;
import jabaclass.settlement.domain.repository.SellerProfileRepository;
import jabaclass.settlement.infrastructure.persistence.SellerProfileJpaRepository;
import lombok.RequiredArgsConstructor;

@Repository
@RequiredArgsConstructor
public class SellerProfileRepositoryAdapter implements SellerProfileRepository {

	private final SellerProfileJpaRepository sellerProfileJpaRepository;

	@Override
	public Optional<SellerProfile> findById(UUID sellerId) {
		return sellerProfileJpaRepository.findById(sellerId);
	}

	@Override
	public SellerProfile saveAndFlush(SellerProfile profile) {
		return sellerProfileJpaRepository.saveAndFlush(profile);
	}
}

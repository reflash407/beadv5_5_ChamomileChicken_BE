package jabaclass.settlement.domain.repository;

import java.util.Optional;
import java.util.UUID;

import jabaclass.settlement.domain.model.grade.SellerProfile;

public interface SellerProfileRepository {
	Optional<SellerProfile> findById(UUID sellerId);

	SellerProfile saveAndFlush(SellerProfile profile);
}

package jabaclass.settlement.infrastructure.persistence;

import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;

import jabaclass.settlement.domain.model.grade.SellerProfile;

public interface SellerProfileJpaRepository extends JpaRepository<SellerProfile, UUID> {
}

package jabaclass.product.infrastructure.persistence;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;

import jabaclass.product.domain.model.ProductUser;
import jabaclass.product.domain.model.status.ReservationStatus;

public interface ProductUserJpaRepository extends JpaRepository<ProductUser, UUID> {
	List<ProductUser> findByProductScheduleId(UUID scheduleId);

	List<ProductUser> findByProductScheduleIdAndStatus(UUID scheduleId, ReservationStatus status);

	Optional<ProductUser> findByOrderId(UUID orderId);
}

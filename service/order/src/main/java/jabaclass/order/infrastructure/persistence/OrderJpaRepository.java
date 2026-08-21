package jabaclass.order.infrastructure.persistence;

import java.util.List;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;

import jabaclass.order.domain.model.Order;
import jabaclass.order.domain.model.OrderStatus;

public interface OrderJpaRepository extends JpaRepository<Order, UUID> {
	@org.springframework.data.jpa.repository.Lock(
		jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
	@org.springframework.data.jpa.repository.Query("select o from Order o where o.id = :id")
	java.util.Optional<Order> findByIdForUpdate(UUID id);

	java.util.Optional<Order> findByUserIdAndRequestKey(UUID userId, String requestKey);

	@org.springframework.data.jpa.repository.Query(
		"select o from Order o where o.status = jabaclass.order.domain.model.OrderStatus.PENDING"
			+ " and (o.nextAttemptAt is null or o.nextAttemptAt <= :now) order by o.createdAt")
	List<Order> findRecoverable(
		java.time.Instant now, org.springframework.data.domain.Pageable pageable);

	List<Order> findAllByIdIn(List<UUID> orderIds);

	List<Order> findAllByUserId(UUID userId);

	List<Order> findAllByUserIdAndStatus(UUID userId, OrderStatus status);
}

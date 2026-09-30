package jabaclass.order.domain.repository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import jabaclass.order.domain.model.Order;
import jabaclass.order.domain.model.OrderStatus;

public interface OrderRepository {

	Optional<Order> findByIdForUpdate(UUID id);

	Optional<Order> findByUserIdAndRequestKey(UUID userId, String key);

	List<Order> findRecoverable(java.time.Instant now);

	Order save(Order order);

	Optional<Order> findById(UUID orderId);

	List<Order> findAllByIds(List<UUID> orderIds);

	List<Order> findAllByUserId(UUID userId);

	List<Order> findAllByUserIdAndStatus(UUID userId, OrderStatus status);
}

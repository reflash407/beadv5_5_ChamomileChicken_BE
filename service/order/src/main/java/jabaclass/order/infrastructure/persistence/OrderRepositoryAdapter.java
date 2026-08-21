package jabaclass.order.infrastructure.persistence;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.stereotype.Repository;

import jabaclass.order.domain.model.Order;
import jabaclass.order.domain.model.OrderStatus;
import jabaclass.order.domain.repository.OrderRepository;
import lombok.RequiredArgsConstructor;

@Repository
@RequiredArgsConstructor
public class OrderRepositoryAdapter implements OrderRepository {

	private final OrderJpaRepository orderJpaRepository;

	public Optional<Order> findByIdForUpdate(UUID id) {
		return orderJpaRepository.findByIdForUpdate(id);
	}

	public Optional<Order> findByUserIdAndRequestKey(UUID user, String key) {
		return orderJpaRepository.findByUserIdAndRequestKey(user, key);
	}

	public List<Order> findRecoverable(java.time.Instant now) {
		return orderJpaRepository.findRecoverable(
			now, org.springframework.data.domain.PageRequest.of(0, 100));
	}

	@Override
	public Order save(Order order) {
		return orderJpaRepository.save(order);
	}

	@Override
	public Optional<Order> findById(UUID orderId) {
		return orderJpaRepository.findById(orderId);
	}

	@Override
	public List<Order> findAllByIds(List<UUID> orderIds) {
		return orderJpaRepository.findAllByIdIn(orderIds);
	}

	@Override
	public List<Order> findAllByUserId(UUID userId) {
		return orderJpaRepository.findAllByUserId(userId);
	}

	@Override
	public List<Order> findAllByUserIdAndStatus(UUID userId, OrderStatus status) {
		return orderJpaRepository.findAllByUserIdAndStatus(userId, status);
	}
}
